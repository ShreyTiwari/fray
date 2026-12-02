package org.pastalab.fray.core.ga.eval

import kotlin.math.ln
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.config.EventPattern
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.fnv1a

/**
 * The stock `constraints` evaluator (§4.2): `sat.cᵢ` is 1 when the first event matching cᵢ's
 * `before` runs before the first matching its `after`. A satisfied constraint is a feature, with
 * the decision that fixed it.
 */
class Constraints(config: EvaluatorConfig) : Evaluator {
  override val name = config.name
  override val needs = setOf(Need.EVENTS, Need.SITES, Need.DECISIONS)
  private val constraints = config.constraints
  private val floor = config.weightFloor
  private val window = config.window

  init {
    require(constraints.isNotEmpty()) { "evaluators.$name: constraints lists none" }
  }

  override fun extract(trace: RunTrace): Extracted {
    val features = HashMap<Long, Int>()
    val firstStep = HashMap<Long, Int>()
    val decidedAt = HashMap<Long, Int>()
    val values = LinkedHashMap<String, Double>()
    for ((c, spec) in constraints) {
      val i = trace.events.indexOfFirst { matches(spec.before, it.id) }
      val j = trace.events.indexOfFirst { matches(spec.after, it.id) }
      val satisfied = i >= 0 && j >= 0 && i < j
      values["sat.$c"] = if (satisfied) 1.0 else 0.0
      if (!satisfied) continue
      val (a, b) = trace.events[i] to trace.events[j]
      val feature = feature(c)
      features[feature] = 1
      firstStep[feature] = b.step
      trace.decidedAt(a, b)?.let { decidedAt[feature] = it }
    }
    return Extracted(features, firstStep, decidedAt, values)
  }

  /**
   * Σ wᵢ · satᵢ / Σ wᵢ, with wᵢ = −ln of the share of recent runs that satisfied cᵢ, at least
   * [floor]; a constraint none satisfied counts as satisfied once in the window.
   */
  override fun score(run: Extracted, campaign: CampaignView): Map<String, Double> {
    var sum = 0.0
    var weights = 0.0
    for (c in constraints.keys) {
      val mean = maxOf(campaign.mean("sat.$c", window), 1.0 / window)
      val w = maxOf(-ln(mean), floor)
      sum += w * (run.values["sat.$c"] ?: 0.0)
      weights += w
    }
    return mapOf("satisfied" to sum / weights)
  }

  companion object {
    fun feature(constraint: String): Long = fnv1a("constraint|$constraint")

    /** A site or resource matches its full name or a dotted suffix of it (`Account.deposit`). */
    fun matches(p: EventPattern, id: EventId): Boolean =
        (p.thread == null || p.thread == id.thread.spawnPath || p.thread == id.thread.name) &&
            (p.site == null || named(p.site, id.site.method)) &&
            (p.op == null || p.op == id.op) &&
            (p.resource == null || id.resource?.name?.let { named(p.resource, it) } == true) &&
            (p.k == null || p.k == id.k)

    private fun named(short: String, full: String) = full == short || full.endsWith(".$short")
  }
}
