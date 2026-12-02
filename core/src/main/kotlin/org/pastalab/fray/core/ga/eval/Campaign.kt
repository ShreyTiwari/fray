package org.pastalab.fray.core.ga.eval

import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.fnv1a

/**
 * What the campaign knows about each evaluator: feature counts, recent runs, and the extracts of
 * runs it was asked to keep.
 */
class Campaign(
    val evaluators: Map<String, Evaluator>,
    /** Each evaluator's window W (§4.3), 200 runs unless given. */
    windows: Map<String, Int> = emptyMap(),
) {
  private class Stats(val window: Int) : CampaignView {
    /** This island's counts; [external] holds the other islands' (§1.6). */
    val counts = HashMap<Long, Int>()
    var external: Map<Long, Int> = emptyMap()
    var externalRuns = 0L

    /** Distinct features in this island's counts or another's. */
    var known = 0
    override var runs = 0
    var q1 = 0
    var q2 = 0
    /** Per recent run: whether it added a feature, and the share of its features that were new. */
    val recent = ArrayDeque<Pair<Boolean, Double>>()
    val recentValues = ArrayDeque<Map<String, Double>>()
    val extracts = HashMap<Long, Extracted>()

    override fun runsWith(feature: Long) = (counts[feature] ?: 0) + (external[feature] ?: 0)

    override fun mean(value: String, lastRuns: Int): Double {
      val last = recentValues.takeLast(lastRuns).mapNotNull { it[value] }
      return if (last.isEmpty()) 0.0 else last.average()
    }

    fun add(x: Extracted): List<Long> {
      runs++
      val fresh = ArrayList<Long>()
      for (feature in x.features.keys) {
        // Q1 and Q2 count the campaign's runs, so they follow the total before this run.
        val before = runsWith(feature)
        if (before == 0) {
          fresh.add(feature)
          known++
        }
        counts.merge(feature, 1, Int::plus)
        when (before) {
          0 -> q1++
          1 -> {
            q1--
            q2++
          }
          2 -> q2--
        }
      }
      val share = if (x.features.isEmpty()) 0.0 else fresh.size.toDouble() / x.features.size
      recent.addLast(fresh.isNotEmpty() to share)
      recentValues.addLast(x.values)
      if (recent.size > window) {
        recent.removeFirst()
        recentValues.removeFirst()
      }
      return fresh
    }
  }

  private val stats = evaluators.mapValues { (name, _) -> Stats(windows[name] ?: 200) }
  var runs = 0L
    private set

  fun add(trace: RunTrace, seed: Long = 0, keep: Boolean = false): RunFeedback {
    val runId = runs++
    val scores = LinkedHashMap<String, Double>()
    val values = LinkedHashMap<String, Double>()
    val attributions = ArrayList<Attribution>()
    val missed = ArrayList<Attribution>()
    for ((name, evaluator) in evaluators) {
      val x = evaluator.extract(trace)
      val s = stats.getValue(name)
      for (feature in s.add(x)) {
        val step = x.firstStep[feature] ?: continue
        trace.events
            .firstOrNull { it.step == step }
            ?.let { attributions.add(Attribution(name, feature, it, x.decidedAt[feature])) }
      }
      for ((feature, step) in x.decidedAt) {
        if (feature in x.features) continue
        val d = trace.decisions.getOrNull(step) ?: continue
        d.pending[d.chosen]?.let { missed.add(Attribution(name, feature, it, step)) }
      }
      if (keep) s.extracts[runId] = x
      evaluator.score(x, s).forEach { (k, v) -> scores["$name.$k"] = v }
      x.values.forEach { (k, v) -> values["$name.$k"] = v }
    }
    return RunFeedback(runId, seed, trace.outcome, scores, values, attributions, missed)
  }

  fun forget(runId: Long) = stats.values.forEach { it.extracts.remove(runId) }

  /** A kept run's extracts, by evaluator. */
  fun extractsOf(runId: Long): Map<String, Extracted> =
      stats.mapNotNull { (name, s) -> s.extracts[runId]?.let { name to it } }.toMap()

  private var adopted = 0L

  /**
   * Keeps another island's run (§1.6), already counted there, under a new id (negative, so it never
   * meets one of this island's runs).
   */
  fun adopt(extracts: Map<String, Extracted>): Long {
    val id = --adopted
    for ((name, x) in extracts) stats[name]?.extracts?.set(id, x)
    return id
  }

  /** How many runs' extracts are kept. */
  fun kept(): Int = stats.values.flatMapTo(HashSet()) { it.extracts.keys }.size

  /** A kept run's features under every evaluator, each tagged with its evaluator. */
  fun featureSet(runId: Long): Set<Long> =
      stats.flatMapTo(HashSet()) { (name, s) ->
        s.extracts[runId]?.features?.keys?.map { mix(it xor fnv1a(name)) } ?: emptyList()
      }

  fun view(evaluator: String): CampaignView = stats.getValue(evaluator)

  fun rescore(runIds: Collection<Long>): Map<Long, Map<String, Double>> =
      runIds.associateWith { id ->
        buildMap {
          for ((name, evaluator) in evaluators) {
            val s = stats.getValue(name)
            val x = s.extracts[id] ?: continue
            evaluator.score(x, s).forEach { (k, v) -> put("$name.$k", v) }
          }
        }
      }

  fun status(evaluator: String): FeatureStatus {
    val s = stats.getValue(evaluator)
    if (s.counts.isEmpty()) return FeatureStatus.NO_FEATURES
    val adding = s.recent.count { it.first }.toDouble() / s.recent.size
    return when {
      adding < 0.01 -> FeatureStatus.SATURATED
      adding > 0.9 && s.recent.map { it.second }.average() > 0.5 -> FeatureStatus.TOO_FINE
      else -> FeatureStatus.INFORMATIVE
    }
  }

  /** Distinct features found, by this island or, after a sync, any other. */
  fun features(evaluator: String) = stats.getValue(evaluator).known

  /** This island's feature counts, by evaluator. */
  fun ownCounts(): Map<String, Map<Long, Int>> = stats.mapValues { it.value.counts }

  /**
   * Replaces the other islands' counts and runs (§1.6): rarity, novelty and completeness become
   * campaign-wide.
   */
  fun setExternal(counts: Map<String, Map<Long, Int>>, runs: Long) {
    for ((name, s) in stats) {
      s.external = counts[name] ?: emptyMap()
      s.externalRuns = runs
      val all = s.counts.keys + s.external.keys
      s.known = all.size
      s.q1 = all.count { s.runsWith(it) == 1 }
      s.q2 = all.count { s.runsWith(it) == 2 }
    }
  }

  /** Chance the next run finds a new feature (STADS): Q1 / runs, over the whole campaign. */
  fun nextRunNewProb(evaluator: String): Double {
    val s = stats.getValue(evaluator)
    val runs = s.runs + s.externalRuns
    return if (runs == 0L) 0.0 else s.q1.toDouble() / runs
  }

  /** Chao2 estimate of the total number of features; bias-corrected when Q2 is 0. */
  fun chao2(evaluator: String): Double {
    val s = stats.getValue(evaluator)
    val q1 = s.q1.toDouble()
    return s.known + if (s.q2 > 0) q1 * q1 / (2.0 * s.q2) else q1 * (q1 - 1) / 2
  }

  /** Each value's mean over the recent runs. */
  fun meanValues(evaluator: String): Map<String, Double> {
    val s = stats.getValue(evaluator)
    return s.recentValues.flatMap { it.keys }.toSet().associateWith { s.mean(it, s.window) }
  }

  /** Two min-hashes of a kept run's features, combined: similar sets give equal values. */
  fun minhash(runId: Long, evaluator: String): Long {
    val features = stats.getValue(evaluator).extracts[runId]?.features?.keys
    if (features.isNullOrEmpty()) return 0
    val a = features.minOf { mix(it xor SEED_A) }
    val b = features.minOf { mix(it xor SEED_B) }
    return mix(a xor java.lang.Long.rotateLeft(b, 32))
  }

  private companion object {
    const val SEED_A = 0x5851F42D4C957F2DL
    const val SEED_B = 0x2545F4914F6CDD1DL

    fun mix(x: Long): Long {
      var z = (x xor (x ushr 30)) * -0x40a7b892e31b1a47L
      z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
      return z xor (z ushr 31)
    }
  }
}
