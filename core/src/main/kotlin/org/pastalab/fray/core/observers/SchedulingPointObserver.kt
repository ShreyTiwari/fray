package org.pastalab.fray.core.observers

import java.nio.file.Path
import kotlin.io.path.div
import kotlin.io.path.writeText
import org.pastalab.fray.core.ThreadContext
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

  override fun onNewSchedule(
      enabledThreads: List<ThreadContext>,
      allThreads: Collection<ThreadContext>,
      scheduled: ThreadContext,
  ) {
    val (method, operation) = locate()
    val counts = byMethod.getOrPut(method) { Counts() }
    counts.points++
    if (enabledThreads.size > 1) counts.choices++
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
    (reportFolder / "scheduling-points.txt").writeText(report())
  }

  override fun saveToReportFolder(path: Path) {}

  private fun locate(): Pair<String, String> =
      walker.walk { frames ->
        var operation = "-"
        for (frame in frames.iterator()) {
          if (frame.className == RUNTIME) {
            operation = frame.methodName.removePrefix("on")
          } else if (INTERNAL.none { frame.className.startsWith(it) }) {
            return@walk "${frame.className}.${frame.methodName}" to operation
          }
        }
        NO_METHOD to operation
      }

  private fun report(): String {
    val points = byMethod.values.sumOf { it.points }
    val choices = byMethod.values.sumOf { it.choices }
    val switches = byMethod.values.sumOf { it.switches }
    val ranked =
        byMethod.entries.sortedWith(
            compareByDescending<Map.Entry<String, Counts>> { it.value.choices }
                .thenByDescending { it.value.points }
        )
    val shown = ranked.take(TOP)
    val rest = ranked.drop(TOP)
    val width = maxOf(6, shown.maxOfOrNull { it.key.length } ?: 0)
    val row = "%-${width}s  %10s  %10s  %8s  %10s  %s"
    return buildString {
      appendLine("Scheduling points over $iterations iterations")
      appendLine()
      appendLine("A scheduling point is where Fray picks the next thread to run. At a choice")
      appendLine("point two or more threads could run; after a switch a different thread ran.")
      appendLine("Each point is attributed to the first application method on the stack of the")
      appendLine("thread that reached it, and to the Fray runtime operation that raised it.")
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
    }
  }

  private fun percent(part: Long, total: Long) = if (total == 0L) 0.0 else 100.0 * part / total

  companion object {
    private const val TOP = 20
    private const val NO_METHOD = "(no application method)"
    private val RUNTIME = Runtime::class.java.name
    private val INTERNAL =
        listOf(
            "org.pastalab.fray.core.",
            "org.pastalab.fray.runtime.",
            "org.pastalab.fray.instrumentation.",
            "org.pastalab.fray.junit.",
            "org.pastalab.fray.rmi.",
            "java.",
            "jdk.",
            "sun.",
            "com.sun.",
            "kotlin.",
        )
    private val walker = StackWalker.getInstance()
  }
}
