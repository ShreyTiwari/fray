package org.pastalab.fray.core.ga

import java.nio.file.Path
import org.pastalab.fray.core.ga.config.GaConfig
import org.pastalab.fray.core.ga.eval.Campaign
import org.pastalab.fray.core.ga.eval.Diagnostics
import org.pastalab.fray.core.ga.eval.buildEvaluators
import org.pastalab.fray.core.ga.trace.TraceRecorder

class GaSession(val config: GaConfig, report: Path) {
  val evaluators = buildEvaluators(config)
  val recorder =
      TraceRecorder(
          report,
          config.scheduler.identity.thread,
          evaluators.values.flatMap { it.needs }.toSet(),
      )
  val campaign = Campaign(evaluators)
  private val diagnostics = Diagnostics(campaign, report, config.diagnostics.everyRuns)

  init {
    recorder.listeners.add {
      campaign.add(it)
      diagnostics.afterRun()
    }
  }
}
