package org.pastalab.fray.core.ga

import java.nio.file.Path
import org.pastalab.fray.core.command.Configuration
import org.pastalab.fray.core.ga.config.Capture
import org.pastalab.fray.core.ga.config.GaConfigLoader
import org.pastalab.fray.core.ga.island.Sync
import org.pastalab.fray.core.ga.trace.MemoryHook
import org.pastalab.fray.instrumentation.base.memory.CaptureScope

object GaInstaller {
  var session: GaSession? = null
    private set

  fun install(config: Configuration, path: String) {
    val island = System.getProperty(ISLAND)?.toInt()
    // Without an island index (a single island, or Fray run directly), island 0's config.
    val islands = GaConfigLoader.islands(Path.of(path))
    val gaConfig = islands[island ?: 0]
    setCapture(gaConfig.feedback.capture)
    val genetic = config.scheduler is GeneticScheduler
    // One Fray process per island (D13), sharing the campaign directory the launcher gives.
    val sync =
        island
            ?.takeIf { genetic }
            ?.let { Sync(Path.of(System.getProperty(CAMPAIGN)), it, islands.map(Sync::groupOf)) }
    val ga = GaSession(gaConfig, config.report, genetic, config.frayLogger, sync)
    if (sync != null) Runtime.getRuntime().addShutdownHook(Thread { ga.engine?.closeIsland() })
    config.scheduleObservers.add(ga.recorder)
    config.testStatusObservers.add(ga.recorder)
    MemoryHook.sink = ga.recorder
    ga.engine?.let { config.scheduler = it.nextRun() }
    session = ga
    config.frayLogger.info("GA config loaded from $path")
  }

  const val ISLAND = "fray.ga.island"
  const val CAMPAIGN = "fray.ga.campaign"

  /** Publishes `feedback.capture` for the instrumenter, which reads it as classes load. */
  private fun setCapture(capture: List<Capture>) {
    val entries = capture.map { listOfNotNull(it.field, it.key).joinToString(" ") }
    if (entries.isEmpty()) System.clearProperty(CaptureScope.PROPERTY)
    else System.setProperty(CaptureScope.PROPERTY, entries.joinToString(";"))
  }
}
