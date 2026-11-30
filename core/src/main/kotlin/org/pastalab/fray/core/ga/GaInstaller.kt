package org.pastalab.fray.core.ga

import java.nio.file.Path
import org.pastalab.fray.core.command.Configuration
import org.pastalab.fray.core.ga.config.GaConfigLoader
import org.pastalab.fray.core.ga.trace.MemoryHook
import org.pastalab.fray.core.ga.trace.TraceRecorder

object GaInstaller {
  var session: GaSession? = null
    private set

  fun install(config: Configuration, path: String) {
    val ga = GaConfigLoader.load(Path.of(path))
    val recorder = TraceRecorder(config.report, ga.scheduler.identity.thread)
    config.scheduleObservers.add(recorder)
    config.testStatusObservers.add(recorder)
    MemoryHook.sink = recorder.names
    session = GaSession(ga, recorder)
    config.frayLogger.info("GA config loaded from $path")
  }
}
