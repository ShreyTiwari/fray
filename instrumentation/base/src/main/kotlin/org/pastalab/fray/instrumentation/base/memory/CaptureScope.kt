package org.pastalab.fray.instrumentation.base.memory

/**
 * The plain fields a GA config captures, read from the system property `fray.ga.capture`: entries
 * separated by `;`, each `<schedule|watch> <target> [key]`, where the target is a field
 * (`pkg.Class#field`) or a method whose field accesses all count (`pkg.Class.method`).
 */
object CaptureScope {
  const val PROPERTY = "fray.ga.capture"

  enum class Mode {
    SCHEDULE,
    WATCH,
  }

  class Entry(val mode: Mode, val key: String?)

  private class Snapshot(
      val raw: String?,
      val fields: Map<String, Map<String, Entry>>,
      val methods: Map<String, Map<String, Entry>>,
  )

  @Volatile private var snapshot = Snapshot(null, emptyMap(), emptyMap())
  private val walker = StackWalker.getInstance()
  private val FRAY =
      listOf(
          "org.pastalab.fray.core.",
          "org.pastalab.fray.runtime.",
          "org.pastalab.fray.instrumentation.",
          "org.pastalab.fray.junit.",
          "org.pastalab.fray.rmi.",
          "kotlin.",
      )

  /**
   * Whether an access to [owner]`#`[name] inside [inClass]`.`[inMethod] is captured; internal
   * names.
   */
  fun matches(owner: String, name: String, inClass: String, inMethod: String): Boolean {
    val s = current()
    return s.fields[owner]?.containsKey(name) == true ||
        s.methods[inClass]?.containsKey(inMethod) == true
  }

  fun schedules(owner: String, name: String) = find(owner, name)?.mode == Mode.SCHEDULE

  /** The observation key of a `watch`-captured field, or null. */
  fun watchKey(owner: String, name: String): String? {
    val entry = find(owner, name)?.takeIf { it.mode == Mode.WATCH } ?: return null
    return entry.key ?: "${owner.replace('/', '.')}#$name"
  }

  private fun find(owner: String, name: String): Entry? {
    val s = current()
    s.fields[owner]?.get(name)?.let {
      return it
    }
    if (s.methods.isEmpty()) return null
    val frame =
        walker.walk { frames ->
          frames.filter { f -> FRAY.none { f.className.startsWith(it) } }.findFirst().orElse(null)
        } ?: return null
    return s.methods[frame.className.replace('.', '/')]?.get(frame.methodName)
  }

  private fun current(): Snapshot {
    val raw = System.getProperty(PROPERTY)
    val s = snapshot
    return if (raw == s.raw) s else parse(raw).also { snapshot = it }
  }

  private fun parse(raw: String?): Snapshot {
    val fields = HashMap<String, HashMap<String, Entry>>()
    val methods = HashMap<String, HashMap<String, Entry>>()
    for (item in raw.orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
      val parts = item.split(' ')
      val entry = Entry(Mode.valueOf(parts[0].uppercase()), parts.getOrNull(2))
      val target = parts[1]
      if ('#' in target) {
        val owner = target.substringBefore('#').replace('.', '/')
        fields.getOrPut(owner) { HashMap() }[target.substringAfter('#')] = entry
      } else {
        val owner = target.substringBeforeLast('.').replace('.', '/')
        methods.getOrPut(owner) { HashMap() }[target.substringAfterLast('.')] = entry
      }
    }
    return Snapshot(raw, fields, methods)
  }
}
