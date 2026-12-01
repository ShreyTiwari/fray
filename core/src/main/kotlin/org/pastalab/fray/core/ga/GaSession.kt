package org.pastalab.fray.core.ga

import java.nio.file.Path
import org.pastalab.fray.core.ga.config.GaConfig
import org.pastalab.fray.core.ga.engine.Engine
import org.pastalab.fray.core.ga.eval.Campaign
import org.pastalab.fray.core.ga.eval.Diagnostics
import org.pastalab.fray.core.ga.eval.Need
import org.pastalab.fray.core.ga.eval.buildEvaluators
import org.pastalab.fray.core.ga.interp.buildInterpreter
import org.pastalab.fray.core.ga.trace.TraceRecorder
import org.pastalab.fray.core.logger.FrayLogger

/** One campaign: config, recorder, campaign statistics and, when the GA schedules, the engine. */
class GaSession(
    val config: GaConfig,
    report: Path,
    withEngine: Boolean = false,
    logger: FrayLogger? = null,
) {
  val evaluators = buildEvaluators(config)
  private val interpreter = if (withEngine) buildInterpreter(config) else null
  val recorder =
      TraceRecorder(
          report,
          config.scheduler.identity.thread,
          evaluators.values.flatMap { it.needs }.toSet() +
              (interpreter?.let { it.needs + Need.EVENTS } ?: emptySet()),
      )
  val campaign = Campaign(evaluators)
  val engine = interpreter?.let { Engine(config, it, recorder, logger) }
  private val diagnostics =
      Diagnostics(campaign, report, config.diagnostics.everyRuns) { engine?.diagnostics(this) }

  init {
    recorder.listeners.add {
      campaign.add(it)
      engine?.runDone(it)
      diagnostics.afterRun()
    }
  }
}
