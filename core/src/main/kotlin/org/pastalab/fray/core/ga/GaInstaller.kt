package org.pastalab.fray.core.ga

import java.nio.file.Path
import org.pastalab.fray.core.ThreadContext
import org.pastalab.fray.core.command.Configuration
import org.pastalab.fray.core.concurrency.operations.RacingOperation
import org.pastalab.fray.core.ga.config.Capture
import org.pastalab.fray.core.ga.config.GaConfigLoader
import org.pastalab.fray.core.ga.trace.MemoryHook
import org.pastalab.fray.core.observers.ResourceTracker
import org.pastalab.fray.instrumentation.base.memory.CaptureScope
import org.pastalab.fray.rmi.ScheduleObserver
import org.pastalab.fray.rmi.TestStatusObserver

object GaInstaller {
  var session: GaSession? = null
    private set

  fun install(config: Configuration, path: String) {
    // One of several parallel campaigns (§1.6) when the launcher gives an index; otherwise the one.
    val index = System.getProperty(PARALLEL)?.toInt()
    val gaConfig = GaConfigLoader.parallel(Path.of(path))[index ?: 0]
    setCapture(gaConfig.feedback.capture)
    val ga =
        GaSession(gaConfig, config.report, config.scheduler is GeneticScheduler, config.frayLogger)
    if (index != null) Runtime.getRuntime().addShutdownHook(Thread { ga.writeFinal() })
    config.scheduleObservers.add(ga.recorder)
    config.testStatusObservers.add(ga.recorder)
    MemoryHook.sink = ga.recorder
    ga.engine?.let { config.scheduler = it.nextRun() }
    session = ga
    System.getProperty(RUN_LOG)?.let { logRuns(config, it) }
    config.frayLogger.info("GA config loaded from $path")
  }

  const val PARALLEL = "fray.ga.parallel"
  const val RUN_LOG = "fray.ga.runLog"

  /**
   * For experiments: one line per run, `<elapsed ms> <runs> <covered timelines> <failed>
   * <timeline>`, where `<timeline>` is the run's resource-ordering fingerprint, as Fray's timeline
   * coverage counts it.
   */
  private fun logRuns(config: Configuration, path: String) {
    val out = java.io.File(path).bufferedWriter()
    val observer =
        object : TestStatusObserver, ScheduleObserver<ThreadContext> {
          var tracker = ResourceTracker()

          override fun onExecutionStart() {
            tracker = ResourceTracker()
          }

          override fun onNewSchedule(
              enabledThreads: List<ThreadContext>,
              allThreads: Collection<ThreadContext>,
              scheduled: ThreadContext,
          ) {
            val operation = scheduled.pendingOperation
            if (operation is RacingOperation)
                tracker.recordAccess(operation.resource, scheduled.index)
          }

          override fun onContextSwitch(current: ThreadContext, next: ThreadContext) {}

          override fun onReportError(throwable: Throwable) {}

          override fun onExecutionDone(bugFound: Throwable?) {
            val timelines = config.timelineCoverage?.getCoverage() ?: -1
            val failed = if (bugFound != null) 1 else 0
            val run = "${config.elapsedTime()} ${config.currentIteration + 1} $timelines $failed"
            out.write("$run ${tracker.fingerprint(2)}\n")
            out.flush()
          }

          override fun saveToReportFolder(path: Path) {}
        }
    config.scheduleObservers.add(observer)
    config.testStatusObservers.add(observer)
  }

  /** Publishes `feedback.capture` for the instrumenter, which reads it as classes load. */
  private fun setCapture(capture: List<Capture>) {
    val entries = capture.map { listOfNotNull(it.field, it.key).joinToString(" ") }
    if (entries.isEmpty()) System.clearProperty(CaptureScope.PROPERTY)
    else System.setProperty(CaptureScope.PROPERTY, entries.joinToString(";"))
  }
}
