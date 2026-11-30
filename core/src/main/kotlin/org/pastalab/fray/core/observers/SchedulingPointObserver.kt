package org.pastalab.fray.core.observers

import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.readLines
import kotlin.io.path.writeText
import org.pastalab.fray.core.ThreadContext
import org.pastalab.fray.core.utils.HelperThread
import org.pastalab.fray.rmi.ScheduleObserver
import org.pastalab.fray.rmi.TestStatusObserver
import org.pastalab.fray.runtime.Runtime

class SchedulingPointObserver(private val reportFolder: Path) :
    ScheduleObserver<ThreadContext>, TestStatusObserver {

  private class Counts {
    var points = 0L
    var choices = 0L
    var switches = 0L
    val operations = mutableMapOf<String, Long>()
  }

  private val byMethod = mutableMapOf<String, Counts>()
  private var lastPoint: Counts? = null
  private var iterations = 0
  private var errors = 0
  private var firstError: String? = null
  private val excluded: Set<String> =
      System.getProperty("fray.schedulingPoints.exclude")?.let { config ->
        Path.of(config)
            .readLines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { it.split(Regex("\\s+")).first() }
            .toSet()
      } ?: emptySet()

  override fun onNewSchedule(
      enabledThreads: List<ThreadContext>,
      allThreads: Collection<ThreadContext>,
      scheduled: ThreadContext,
  ) {
    val (method, operation) = locate()
    val counts = byMethod.getOrPut(method) { Counts() }
    counts.points++
    if (enabledThreads.size > 1 && enabledThreads.any { it.thread === Thread.currentThread() }) {
      counts.choices++
    }
    counts.operations.merge(operation, 1L) { a, b -> a + b }
    lastPoint = counts
  }

  override fun onContextSwitch(current: ThreadContext, next: ThreadContext) {
    lastPoint?.let { it.switches++ }
  }

  override fun onExecutionStart() {}

  override fun onReportError(throwable: Throwable) {}

  override fun onExecutionDone(bugFound: Throwable?) {
    iterations++
    if (bugFound != null) {
      errors++
      firstError = firstError ?: bugFound.toString().lineSequence().first()
    }
    (reportFolder / "scheduling-points.txt").writeText(report())
  }

  override fun saveToReportFolder(path: Path) {}

  private fun locate(): Pair<String, String> {
    if (Thread.currentThread() is HelperThread) return HELPER_THREAD to "-"
    return walker.walk { frames ->
      var operation = "-"
      var firstLibraryMethod: String? = null
      for (frame in frames.iterator()) {
        val className = frame.className
        when {
          FRAY.any { className.startsWith(it) } ->
              if (className == RUNTIME && firstLibraryMethod == null) {
                operation =
                    frame.methodName.removePrefix("on").replaceFirstChar { it.uppercaseChar() }
              }
          LIBRARIES.any { className.startsWith(it) } ->
              firstLibraryMethod = firstLibraryMethod ?: "$className.${frame.methodName}"
          else -> return@walk "$className.${frame.methodName}" to operation
        }
      }
      (firstLibraryMethod ?: NO_METHOD) to operation
    }
  }

  private fun report(): String {
    val points = byMethod.values.sumOf { it.points }
    val choices = byMethod.values.sumOf { it.choices }
    val switches = byMethod.values.sumOf { it.switches }
    val hidden = byMethod.filterKeys { it in excluded }
    val ranked =
        byMethod.entries
            .filter { it.key !in excluded }
            .sortedWith(
                compareByDescending<Map.Entry<String, Counts>> { it.value.choices }
                    .thenByDescending { it.value.points }
            )
    val shown = ranked.take(TOP)
    val rest = ranked.drop(TOP)
    val width = maxOf(6, shown.maxOfOrNull { it.key.length } ?: 0)
    val row = "%-${width}s  %10s  %10s  %8s  %10s  %s"
    return buildString {
      append("Scheduling points over $iterations iterations")
      appendLine(if (errors > 0) ", $errors of which ended with an error" else "")
      firstError?.let { appendLine("First error: $it") }
      appendLine()
      appendLine("A scheduling point is where Fray picks the next thread to run. At a choice")
      appendLine("point the thread that reached it could keep running and another thread could")
      appendLine("run instead; after a switch a different thread ran. Each point is attributed")
      appendLine("to the Fray runtime operation that raised it and to the first method on the")
      appendLine("stack outside Fray, the JDK and Kotlin, or to the first JDK or Kotlin method")
      appendLine("if there is none. $HELPER_THREAD marks decisions Fray makes after a thread")
      appendLine("blocks or exits.")
      appendLine()
      appendLine("Per iteration (mean)")
      appendLine("  scheduling points  %.1f".format(points.toDouble() / iterations))
      appendLine("  choice points      %.1f".format(choices.toDouble() / iterations))
      appendLine("  switches           %.1f".format(switches.toDouble() / iterations))
      appendLine()
      appendLine("Methods, most choice points first (totals over all iterations)")
      appendLine(row.format("method", "points", "choices", "choices%", "switches", "operations"))
      for ((method, counts) in shown) {
        val operations =
            counts.operations.entries.sortedByDescending { it.value }.joinToString(", ") { it.key }
        val share = "%.1f".format(percent(counts.choices, choices))
        appendLine(
            row.format(method, counts.points, counts.choices, share, counts.switches, operations)
        )
      }
      if (rest.isNotEmpty()) {
        val share = percent(rest.sumOf { it.value.choices }, choices)
        appendLine("%d more methods with %.1f%% of choice points".format(rest.size, share))
      }
      if (excluded.isNotEmpty()) {
        val share = percent(hidden.values.sumOf { it.choices }, choices)
        appendLine(
            "%d of the %d excluded methods ran and are not listed, with %.1f%% of choice points"
                .format(hidden.size, excluded.size, share)
        )
      }
    }
  }

  private fun percent(part: Long, total: Long) = if (total == 0L) 0.0 else 100.0 * part / total

  companion object {
    private const val TOP = 20
    private const val HELPER_THREAD = "(Fray helper thread)"
    private const val NO_METHOD = "(no method outside Fray)"
    private val RUNTIME = Runtime::class.java.name
    private val FRAY =
        listOf(
            "org.pastalab.fray.core.",
            "org.pastalab.fray.runtime.",
            "org.pastalab.fray.instrumentation.",
            "org.pastalab.fray.junit.",
            "org.pastalab.fray.rmi.",
        )
    private val LIBRARIES = listOf("java.", "jdk.", "sun.", "com.sun.", "kotlin.")
    private val walker = StackWalker.getInstance()
  }
}
