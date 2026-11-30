package org.pastalab.fray.core.ga

import java.nio.file.Path
import org.pastalab.fray.core.command.Configuration
import org.pastalab.fray.core.ga.config.GaConfigLoader
import org.pastalab.fray.core.ga.trace.MemoryHook

object GaInstaller {
  var session: GaSession? = null
    private set

  fun install(config: Configuration, path: String) {
    val ga = GaSession(GaConfigLoader.load(Path.of(path)), config.report)
    config.scheduleObservers.add(ga.recorder)
    config.testStatusObservers.add(ga.recorder)
    MemoryHook.sink = ga.recorder.names
    session = ga
    config.frayLogger.info("GA config loaded from $path")
  }
}
