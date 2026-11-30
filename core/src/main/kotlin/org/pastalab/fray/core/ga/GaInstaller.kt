package org.pastalab.fray.core.ga

import java.nio.file.Path
import org.pastalab.fray.core.command.Configuration
import org.pastalab.fray.core.ga.config.GaConfigLoader

object GaInstaller {
  var session: GaSession? = null
    private set

  fun install(config: Configuration, path: String) {
    session = GaSession(GaConfigLoader.load(Path.of(path)))
    config.frayLogger.info("GA config loaded from $path")
  }
}
