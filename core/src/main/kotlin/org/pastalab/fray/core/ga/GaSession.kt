package org.pastalab.fray.core.ga

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.writeText
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.pastalab.fray.core.ga.config.GaConfig
import org.pastalab.fray.core.ga.config.RatingsUse
import org.pastalab.fray.core.ga.engine.Engine
import org.pastalab.fray.core.ga.engine.Ratings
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
    private val report: Path,
    withEngine: Boolean = false,
    logger: FrayLogger? = null,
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
        Engine(config, it, recorder, campaign, diagnostics, report, logger, ratings)
      }

  init {
    recorder.listeners.add {
      if (engine != null) engine.runDone(it) else campaign.add(it)
      diagnostics.afterRun()
    }
  }

  /**
   * For the launcher, when this is one of several parallel campaigns (§1.6): its runs, bugs and
   * features, written to `<report>/ga/final.json` as the process ends.
   */
  fun writeFinal() {
    val line = buildJsonObject {
      put("runs", campaign.runs)
      putJsonArray("hall_of_fame") {
        engine?.hallOfFame?.entries?.values?.forEach { e ->
          addJsonObject {
            put("signature", e.signature)
            put("run", e.run)
            put("wall_s", e.wallS)
          }
        }
      }
      putJsonObject("features") {
        for (name in campaign.evaluators.keys) {
          putJsonArray(name) { campaign.featureKeys(name).forEach { add(JsonPrimitive(it)) } }
        }
      }
    }
    (report / "ga").createDirectories()
    (report / "ga" / "final.json").writeText(line.toString())
  }
}
