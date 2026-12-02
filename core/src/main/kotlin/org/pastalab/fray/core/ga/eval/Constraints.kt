package org.pastalab.fray.core.ga.eval

import kotlin.math.ln
import org.pastalab.fray.core.ga.config.ConstraintConfig
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.config.EventPattern
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.EventNamer
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.fnv1a

/**
 * The stock `constraints` evaluator (§4.2): `sat.cᵢ` is 1 when the first event matching cᵢ's
 * `before` runs before the first matching its `after`. A satisfied constraint is a feature, with
 * the decision that fixed it; an unsatisfied one keeps the decision that put its `after` first, for
 * `reset` and `swap` to aim at.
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
      if (i < 0 || j < 0 || i == j) continue
      val (a, b) = trace.events[i] to trace.events[j]
      val feature = feature(c)
      if (satisfied) {
        features[feature] = 1
        firstStep[feature] = b.step
        trace.decidedAt(a, b)?.let { decidedAt[feature] = it }
      } else {
        trace.decidedAt(b, a)?.let { decidedAt[feature] = it }
      }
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

    /**
     * D14: the orders before a failure. The resources the failing thread touched in its last
     * [lastEvents] events at program sites; on them, each event paired with the last earlier
     * conflicting event of another thread, both at program sites, the last [max] pairs.
     */
    fun fromFailure(trace: RunTrace, lastEvents: Int, max: Int): Map<String, ConstraintConfig> {
      val failing = trace.failing ?: return emptyMap()
      fun inProgram(e: Event) = EventNamer.inProgram(e.id.site.method)
      val touched =
          trace.events
              .filter { it.id.thread == failing && inProgram(it) }
              .takeLast(lastEvents)
              .mapNotNullTo(HashSet()) { it.id.resource }
      return trace
          .conflictingPairs()
          .filter { (a, b) -> b.id.resource in touched && inProgram(a) && inProgram(b) }
          .takeLast(max)
          .withIndex()
          .associate { (i, pair) ->
            "c${i + 1}" to ConstraintConfig(pattern(pair.first.id), pattern(pair.second.id))
          }
    }

    /** Without recorded sites, every site is empty, so the pattern leaves it out. */
    private fun pattern(id: EventId) =
        EventPattern(
            id.thread.spawnPath,
            id.site.method.ifEmpty { null },
            id.op,
            id.resource?.name,
            id.k,
        )
  }
}
