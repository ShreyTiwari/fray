package org.pastalab.fray.core.ga.eval

import kotlin.math.abs
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.trace.RunTrace

/**
 * The stock `state_target` evaluator (§4.2): the closest an observation under `key` came to
 * `target`, and `frontier_step`, where it first came that close. Scores 1 − distance / `scale`, at
 * least 0.
 */
class StateTarget(config: EvaluatorConfig) : Evaluator {
  override val name = config.name
  override val needs = setOf(Need.OBSERVATIONS)
  private val key = requireNotNull(config.key) { "evaluators.$name: state_target needs a key" }
  private val target =
      requireNotNull(config.target) { "evaluators.$name: state_target needs a target" }
  private val scale =
      requireNotNull(config.scale) { "evaluators.$name: state_target needs a scale" }

  init {
    require(scale > 0) { "evaluators.$name: scale must be positive" }
  }

  override fun extract(trace: RunTrace): Extracted {
    var best: Double? = null
    var frontier = 0
    for (o in trace.observations) {
      if (o.key != key) continue
      val d = abs(o.value - target)
      if (best == null || d < best) {
        best = d
        frontier = o.step
      }
    }
    best ?: return Extracted()
    return Extracted(values = mapOf("distance" to best, "frontier_step" to frontier.toDouble()))
  }

  override fun score(run: Extracted, campaign: CampaignView): Map<String, Double> {
    val d = run.values["distance"] ?: return mapOf("closeness" to 0.0)
    return mapOf("closeness" to maxOf(0.0, 1 - d / scale))
  }
}
