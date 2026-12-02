package org.pastalab.fray.core.ga

import java.nio.file.Path
import org.pastalab.fray.core.ga.config.GaConfig
import org.pastalab.fray.core.ga.config.RatingsUse
import org.pastalab.fray.core.ga.engine.Engine
import org.pastalab.fray.core.ga.engine.Ratings
import org.pastalab.fray.core.ga.eval.Campaign
import org.pastalab.fray.core.ga.eval.Diagnostics
import org.pastalab.fray.core.ga.eval.Need
import org.pastalab.fray.core.ga.eval.buildEvaluators
import org.pastalab.fray.core.ga.interp.buildInterpreter
import org.pastalab.fray.core.ga.island.Sync
import org.pastalab.fray.core.ga.trace.TraceRecorder
import org.pastalab.fray.core.logger.FrayLogger

/** One campaign: config, recorder, campaign statistics and, when the GA schedules, the engine. */
class GaSession(
    val config: GaConfig,
    report: Path,
    withEngine: Boolean = false,
    logger: FrayLogger? = null,
    /** This island's link to the others, when the campaign has several (§1.6). */
    sync: Sync? = null,
) {
  val evaluators = buildEvaluators(config)
  private val interpreter = if (withEngine) buildInterpreter(config) else null

  /** The deprioritize skill's file (§2.5), unless there is none or its `use` is `off`. */
  val ratings: Ratings? =
      config.scheduler.ratings
          .takeIf { it.file != null && it.use != RatingsUse.OFF }
          ?.let { Ratings.load(Path.of(it.file!!), it.floor) }
  val recorder =
      TraceRecorder(
          report,
          config.scheduler.identity.thread,
          evaluators.values.flatMap { it.needs }.toSet() +
              (interpreter?.let { it.needs + Need.EVENTS } ?: emptySet()) +
              (if (ratings != null) setOf(Need.SITES, Need.DECISIONS) else emptySet()),
          ratings?.let { r -> r::rating },
      )
  val campaign = Campaign(evaluators, config.evaluators.associate { it.name to it.window })
  private val diagnostics =
      Diagnostics(campaign, report, config.diagnostics.everyRuns) { engine?.diagnostics(this) }
  val engine: Engine? =
      interpreter?.let {
        Engine(config, it, recorder, campaign, diagnostics, report, logger, ratings, sync)
      }

  init {
    recorder.listeners.add {
      if (engine != null) engine.runDone(it) else campaign.add(it)
      diagnostics.afterRun()
    }
  }
}
