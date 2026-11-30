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
    val gaConfig = GaConfigLoader.load(Path.of(path))
    setCapture(gaConfig.feedback.capture)
    val ga = GaSession(gaConfig, config.report)
    config.scheduleObservers.add(ga.recorder)
    config.testStatusObservers.add(ga.recorder)
    MemoryHook.sink = ga.recorder
    session = ga
    config.frayLogger.info("GA config loaded from $path")
  }

  /** Publishes `feedback.capture` for the instrumenter, which reads it as classes load. */
  private fun setCapture(capture: List<Capture>) {
    val entries =
        capture.map {
          val target =
              requireNotNull(it.field ?: it.method) {
                "feedback.capture: an entry needs field or method"
              }
          listOfNotNull(it.mode.name.lowercase(), target, it.key).joinToString(" ")
        }
    if (entries.isEmpty()) System.clearProperty(CaptureScope.PROPERTY)
    else System.setProperty(CaptureScope.PROPERTY, entries.joinToString(";"))
  }
}
