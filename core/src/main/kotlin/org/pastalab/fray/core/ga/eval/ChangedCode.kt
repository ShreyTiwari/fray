package org.pastalab.fray.core.ga.eval

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import org.pastalab.fray.instrumentation.agent.asm.ClassReader
import org.pastalab.fray.instrumentation.agent.asm.ClassVisitor
import org.pastalab.fray.instrumentation.agent.asm.Label
import org.pastalab.fray.instrumentation.agent.asm.MethodVisitor
import org.pastalab.fray.instrumentation.agent.asm.Opcodes

/**
 * The code a diff changes (§4.2, `scope: changed`): the methods whose lines it changes, as
 * `class.method`, and the fields those methods access, as `class#field`.
 */
class ChangedCode(val methods: Set<String>, val fields: Set<String>) {
  companion object {
    fun load(diff: Path, classpath: String): ChangedCode =
        parse(diff.readText(), classpathEntries(classpath))

    /** Changed lines map to methods through the line tables of the classes on [classpath]. */
    fun parse(diff: String, classpath: List<Path>): ChangedCode {
      val methods = HashSet<String>()
      val fields = HashSet<String>()
      for ((file, lines) in changedLines(diff)) {
        val spans = ArrayList<Triple<String, IntRange, Set<String>>>()
        for (bytes in classesOf(file, classpath)) {
          visit(bytes) { method, methodLines, accessed ->
            if (methodLines.isNotEmpty()) {
              spans.add(Triple(method, methodLines.min()..methodLines.max(), accessed))
            }
          }
        }
        // A line belongs to the methods with the narrowest span of lines holding it, so a lambda's
        // lines are its own rather than its enclosing method's.
        for (line in lines) {
          val holding = spans.filter { line in it.second }
          val narrowest = holding.minOfOrNull { it.second.last - it.second.first } ?: continue
          for ((method, span, accessed) in holding) {
            if (span.last - span.first == narrowest) {
              methods.add(method)
              fields.addAll(accessed)
            }
          }
        }
      }
      return ChangedCode(methods, fields)
    }

    /**
     * Each new file's changed lines: added lines, and for a deletion the lines either side of it.
     */
    fun changedLines(diff: String): Map<String, Set<Int>> {
      val changed = LinkedHashMap<String, MutableSet<Int>>()
      var file: String? = null
      var line = 0
      var oldLeft = 0
      var newLeft = 0
      for (text in diff.lines()) {
        if (oldLeft > 0 || newLeft > 0) {
          val lines = file?.let { changed.getOrPut(it) { HashSet() } }
          when (text.firstOrNull()) {
            '+' -> {
              lines?.add(line++)
              newLeft--
            }
            '-' -> {
              lines?.add(line - 1)
              lines?.add(line)
              oldLeft--
            }
            '\\' -> {}
            else -> {
              line++
              oldLeft--
              newLeft--
            }
          }
          continue
        }
        if (text.startsWith("+++ ")) {
          val path = text.removePrefix("+++ ").substringBefore('\t').trim()
          file = if (path == "/dev/null") null else path.removePrefix("b/")
        } else if (text.startsWith("@@")) {
          val m = HUNK.find(text) ?: continue
          oldLeft = m.groupValues[2].ifEmpty { "1" }.toInt()
          newLeft = m.groupValues[4].ifEmpty { "1" }.toInt()
          // An empty new range starts at the line before the change.
          line = m.groupValues[3].toInt() + if (newLeft == 0) 1 else 0
        }
      }
      return changed
    }

    private val HUNK = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@""")

    private fun classpathEntries(classpath: String): List<Path> =
        classpath
            .split(File.pathSeparator)
            .filter { it.isNotEmpty() }
            .flatMap { entry ->
              if (entry.endsWith("*")) {
                val dir = Path.of(entry.removeSuffix("*").ifEmpty { "." })
                if (!dir.isDirectory()) emptyList()
                else
                    Files.list(dir).use { s ->
                      s.iterator().asSequence().filter { it.toString().endsWith(".jar") }.toList()
                    }
              } else {
                listOf(Path.of(entry))
              }
            }

    /**
     * The class files compiled from [file]: in the longest trailing part of its directory that is a
     * package on [classpath], those whose source file attribute names it.
     */
    private fun classesOf(file: String, classpath: List<Path>): List<ByteArray> {
      val parts = file.split('/')
      val name = parts.last()
      val dirs = parts.dropLast(1)
      for (start in dirs.indices.plus(dirs.size)) {
        val pkg = dirs.drop(start).joinToString("/")
        val found = classpath.flatMap { classesIn(it, pkg) }.filter { sourceOf(it) == name }
        if (found.isNotEmpty()) return found
      }
      return emptyList()
    }

    private fun classesIn(entry: Path, pkg: String): List<ByteArray> =
        when {
          entry.isDirectory() -> {
            val dir = if (pkg.isEmpty()) entry else entry.resolve(pkg)
            if (!dir.isDirectory()) emptyList()
            else
                Files.list(dir).use { s ->
                  s.iterator()
                      .asSequence()
                      .filter { it.toString().endsWith(".class") && it.isRegularFile() }
                      .map { Files.readAllBytes(it) }
                      .toList()
                }
          }
          entry.isRegularFile() && entry.toString().endsWith(".jar") ->
              JarFile(entry.toFile()).use { jar ->
                val prefix = if (pkg.isEmpty()) "" else "$pkg/"
                jar.entries()
                    .toList()
                    .filter {
                      it.name.startsWith(prefix) &&
                          it.name.endsWith(".class") &&
                          '/' !in it.name.removePrefix(prefix)
                    }
                    .map { e -> jar.getInputStream(e).use { it.readBytes() } }
              }
          else -> emptyList()
        }

    private fun sourceOf(bytes: ByteArray): String? {
      var source: String? = null
      ClassReader(bytes)
          .accept(
              object : ClassVisitor(Opcodes.ASM9) {
                override fun visitSource(s: String?, debug: String?) {
                  source = s
                }
              },
              ClassReader.SKIP_CODE,
          )
      return source
    }

    /** Calls [onMethod] with each method's name, its lines and the fields it accesses. */
    private fun visit(bytes: ByteArray, onMethod: (String, Set<Int>, Set<String>) -> Unit) {
      val reader = ClassReader(bytes)
      val owner = reader.className.replace('/', '.')
      reader.accept(
          object : ClassVisitor(Opcodes.ASM9) {
            override fun visitMethod(
                access: Int,
                name: String,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String>?,
            ): MethodVisitor =
                object : MethodVisitor(Opcodes.ASM9) {
                  val lines = HashSet<Int>()
                  val fields = HashSet<String>()

                  override fun visitLineNumber(line: Int, start: Label?) {
                    lines.add(line)
                  }

                  override fun visitFieldInsn(
                      opcode: Int,
                      fieldOwner: String,
                      field: String,
                      descriptor: String?,
                  ) {
                    fields.add("${fieldOwner.replace('/', '.')}#$field")
                  }

                  override fun visitEnd() = onMethod("$owner.$name", lines, fields)
                }
          },
          ClassReader.SKIP_FRAMES,
      )
    }
  }
}
