package org.pastalab.fray.core.ga.eval

import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.trace.RunTrace

/**
 * The stock `waypoints` evaluator (§4.2): how many of the waypoints the run reached in order, and
 * `frontier_step`, the step of the last one it reached.
 */
class Waypoints(config: EvaluatorConfig) : Evaluator {
  override val name = config.name
  override val needs = setOf(Need.OBSERVATIONS)
  private val sequence = config.waypoints

  init {
    require(sequence.isNotEmpty()) { "evaluators.$name: waypoints lists none" }
  }

  override fun extract(trace: RunTrace): Extracted {
    var reached = 0
    var frontier: Int? = null
    for (w in trace.waypoints) {
      if (reached < sequence.size && w.name == sequence[reached]) {
        reached++
        frontier = w.step
      }
    }
    val values = linkedMapOf("reached" to reached.toDouble())
    frontier?.let { values["frontier_step"] = it.toDouble() }
    return Extracted(values = values)
  }

  override fun score(run: Extracted, campaign: CampaignView): Map<String, Double> =
      mapOf("progress" to (run.values["reached"] ?: 0.0) / sequence.size)
}
