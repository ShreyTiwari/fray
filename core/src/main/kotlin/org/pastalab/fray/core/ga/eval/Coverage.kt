package org.pastalab.fray.core.ga.eval

import kotlin.math.abs
import org.pastalab.fray.core.concurrency.operations.RacingOperation
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.fnv1a

/** The stock `coverage` evaluator: features of one kind, scored by rarity or novelty. */
class Coverage(private val config: EvaluatorConfig) : Evaluator {
  override val name = config.name
  private val kind = config.kind ?: "hb_edge"
  override val needs =
      when (kind) {
        "hb_edge" -> setOf(Need.EVENTS, Need.SITES, Need.DECISIONS)
        "hb_class" -> setOf(Need.EVENTS, Need.SITES)
        "state" -> setOf(if (config.key == "result") Need.RESULT else Need.OBSERVATIONS)
        else -> throw IllegalArgumentException("evaluators.$name: unknown kind '$kind'")
      }
  private val bucket = bucketing(config.bucket)
  private val threads = config.scope.threads.map(::glob)
  private val sites = config.scope.sites.map(::glob)
  private val resources = config.scope.resources.map(::glob)

  init {
    require(config.score == "rarity" || config.score == "novelty") {
      "evaluators.$name: unknown score '${config.score}'"
    }
  }

  override fun extract(trace: RunTrace): Extracted =
      when (kind) {
        "hb_edge" -> hbEdges(trace)
        "state" -> state(trace)
        else -> hbClass(trace)
      }

  override fun score(run: Extracted, campaign: CampaignView): Map<String, Double> {
    val keys = run.features.keys
    val value =
        if (config.score == "novelty") keys.count { campaign.runsWith(it) == 1 }.toDouble()
        else keys.sumOf { 1.0 / campaign.runsWith(it).coerceAtLeast(1) }
    return mapOf(config.score to value)
  }

  private fun hbEdges(trace: RunTrace): Extracted {
    val features = HashMap<Long, Int>()
    val firstStep = HashMap<Long, Int>()
    val decidedAt = HashMap<Long, Int>()
    for ((a, b) in conflictingPairs(trace)) {
      if (!inScope(a.id, b.id)) continue
      if (config.writesToReads && (a.id.op != Op.WRITE || b.id.op != Op.READ)) continue
      val feature = hbEdge(a.id, b.id, config.occurrence)
      if (features.merge(feature, 1, Int::plus) == 1) {
        firstStep[feature] = b.step
        trace.decidedAt(a, b)?.let { decidedAt[feature] = it }
      }
    }
    return Extracted(features, firstStep, decidedAt)
  }

  /** Each event paired with the last earlier event of another thread that conflicts with it. */
  private fun conflictingPairs(trace: RunTrace): List<Pair<Event, Event>> {
    val earlier = HashMap<Pair<Class<*>, Int>, MutableList<Event>>()
    val pairs = ArrayList<Pair<Event, Event>>()
    for (b in trace.events) {
      val op = trace.operations[b] as? RacingOperation ?: continue
      val group = earlier.getOrPut(op.javaClass to op.resource) { ArrayList() }
      group
          .lastOrNull { it.id.thread != b.id.thread && trace.conflicts(it, b) }
          ?.let { pairs.add(it to b) }
      group.add(b)
    }
    return pairs
  }

  private fun state(trace: RunTrace): Extracted {
    val features = HashMap<Long, Int>()
    val firstStep = HashMap<Long, Int>()
    for (o in trace.observations) {
      if (config.key != null && o.key != config.key) continue
      val feature = stateFeature(o.key, bucket(o.value))
      if (features.merge(feature, 1, Int::plus) == 1) firstStep[feature] = o.step
    }
    return Extracted(features, firstStep)
  }

  /**
   * One feature per run: each resource's order of conflicting events, reads between writes as sets.
   */
  private fun hbClass(trace: RunTrace): Extracted {
    val orders =
        byResource(trace)
            .map { events ->
              val blocks = ArrayList<List<Event>>()
              for (e in events) {
                val last = blocks.lastOrNull()
                if (last == null || last.any { trace.conflicts(it, e) }) blocks.add(listOf(e))
                else blocks[blocks.size - 1] = last + e
              }
              "${events[0].id.resource}:" +
                  blocks.joinToString(";") { block ->
                    block.map { text(it.id, true) }.sorted().joinToString(",")
                  }
            }
            .sorted()
    return Extracted(features = mapOf(fnv1a("hb_class|" + orders.joinToString("\n")) to 1))
  }

  private fun byResource(trace: RunTrace): Collection<List<Event>> {
    val groups = LinkedHashMap<Pair<Class<*>, Int>, MutableList<Event>>()
    for (e in trace.events) {
      val op = trace.operations[e] as? RacingOperation ?: continue
      groups.getOrPut(op.javaClass to op.resource) { ArrayList() }.add(e)
    }
    return groups.values
  }

  private fun inScope(a: EventId, b: EventId): Boolean {
    val ends = listOf(a, b)
    return (threads.isEmpty() ||
        ends.any { e ->
          threads.any { it.matches(e.thread.spawnPath) || it.matches(e.thread.name) }
        }) &&
        (sites.isEmpty() || ends.any { e -> sites.any { it.matches(e.site.method) } }) &&
        (resources.isEmpty() || resources.any { b.resource != null && it.matches(b.resource.name) })
  }

  companion object {
    fun hbEdge(a: EventId, b: EventId, occurrence: Boolean): Long =
        fnv1a("hb_edge|${text(a, occurrence)}|${text(b, occurrence)}|${b.resource}")

    fun stateFeature(key: String, bucket: Long): Long = fnv1a("state|$key|$bucket")

    private fun text(e: EventId, occurrence: Boolean) =
        "${e.thread.spawnPath}/${e.thread.name}|${e.site.method}|${e.op}" +
            if (occurrence) "|${e.k}" else ""

    private fun glob(pattern: String) =
        Regex(pattern.split("*").joinToString(".*") { Regex.escape(it) })

    private fun bucketing(spec: String): (Long) -> Long =
        when {
          spec == "exact" -> { v -> v }
          spec == "log2" -> { v ->
                java.lang.Long.signum(v) * (64L - java.lang.Long.numberOfLeadingZeros(abs(v)))
              }
          spec.startsWith("width(") && spec.endsWith(")") -> {
            val w = spec.removePrefix("width(").removeSuffix(")").toLong()
            ({ v -> Math.floorDiv(v, w) })
          }
          else -> throw IllegalArgumentException("unknown bucketing '$spec'")
        }
  }
}
