package org.pastalab.fray.core.ga.engine

/**
 * Adaptive pursuit (Thierens 2005) over the operators that can act: each operator's quality follows
 * its recent rewards at rate [alpha]; a base distribution moves at rate [beta] toward the best
 * operator, and each operator's probability is the floor plus its share of the rest (§1.5).
 */
class OperatorCredit(
    shares: Map<String, Double>,
    private val floor: Double,
    private val alpha: Double,
    private val beta: Double,
) {
  private val base = HashMap(shares)
  private val quality = HashMap<String, Double>()

  private fun normalized(enabled: Collection<String>): Map<String, Double> {
    val raw = enabled.associateWith { maxOf(base[it] ?: 0.0, 0.0) }
    val total = raw.values.sum()
    return if (total > 0) raw.mapValues { it.value / total } else raw.mapValues { 1.0 / raw.size }
  }

  /** The probabilities of the [enabled] operators: each at least the floor, summing to 1. */
  fun probabilities(enabled: Collection<String>): Map<String, Double> {
    if (enabled.isEmpty()) return emptyMap()
    val f = minOf(floor, 1.0 / enabled.size)
    return normalized(enabled).mapValues { f + (1 - f * enabled.size) * it.value }
  }

  /** Credits [operator] with [reward] and moves the [enabled] operators toward the best one. */
  fun reward(operator: String, reward: Double, enabled: Collection<String>) {
    val q = quality[operator] ?: 0.0
    quality[operator] = q + alpha * (reward - q)
    if (enabled.isEmpty()) return
    val best = enabled.maxBy { quality[it] ?: 0.0 }
    for ((op, p) in normalized(enabled)) base[op] = p + beta * ((if (op == best) 1.0 else 0.0) - p)
  }

  /** The operator's quality: its recent mean reward. */
  fun quality(operator: String) = quality[operator] ?: 0.0
}
