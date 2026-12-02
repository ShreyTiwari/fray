package org.pastalab.fray.core.ga

import java.nio.file.Path
import org.pastalab.fray.core.command.Configuration
import org.pastalab.fray.core.ga.config.Capture
import org.pastalab.fray.core.ga.config.GaConfigLoader
import org.pastalab.fray.core.ga.trace.MemoryHook
import org.pastalab.fray.instrumentation.base.memory.CaptureScope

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
    config.frayLogger.info("GA config loaded from $path")
  }

  const val PARALLEL = "fray.ga.parallel"

  /** Publishes `feedback.capture` for the instrumenter, which reads it as classes load. */
  private fun setCapture(capture: List<Capture>) {
    val entries = capture.map { listOfNotNull(it.field, it.key).joinToString(" ") }
    if (entries.isEmpty()) System.clearProperty(CaptureScope.PROPERTY)
    else System.setProperty(CaptureScope.PROPERTY, entries.joinToString(";"))
  }
}
