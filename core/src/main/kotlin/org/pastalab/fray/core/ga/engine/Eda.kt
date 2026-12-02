package org.pastalab.fray.core.ga.engine

import java.util.Random
import kotlin.math.sqrt
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.interp.ParamSpec

/**
 * Extension E2 (§8): estimation of distribution for parameter genes. Each generation, a Gaussian
 * per gene is refit to the [topFraction] best individuals without pinned draws; a child takes
 * sampled genes and a fresh seed for every draw.
 */
class Eda(private val topFraction: Double, private val params: () -> Map<String, ParamSpec>) :
    Operator {
  override val name = "eda"
  override val arity = 0
  override val needs = setOf(OperatorInput.UNPINNED_PARENT)

  private var mean = emptyMap<String, Double>()
  private var spread = emptyMap<String, Double>()

  /** Refits each gene's mean and spread to the best individuals without pinned draws. */
  fun refit(population: Population) {
    val free = population.best(population.members.size).filter { !it.pinned }
    if (free.isEmpty()) return
    val top = free.take(maxOf(1, (free.size * topFraction).toInt()))
    val specs = params()
    mean =
        specs.mapValues { (name, spec) ->
          top.map { it.genome.params[name] ?: spec.default }.average()
        }
    spread =
        specs.mapValues { (name, spec) ->
          val values = top.map { it.genome.params[name] ?: spec.default }
          val m = mean.getValue(name)
          sqrt(values.sumOf { (it - m) * (it - m) } / values.size)
        }
  }

  override fun apply(parents: List<Individual>, rng: Random): Genome {
    val genes =
        params().mapValues { (name, spec) ->
          val m = mean[name]
          if (m == null) {
            spec.range.start + rng.nextDouble() * (spec.range.endInclusive - spec.range.start)
          } else {
            (m + rng.nextGaussian() * spread.getValue(name)).coerceIn(spec.range)
          }
        }
    return Genome(params = genes, sources = listOf(DrawSource(Scope.All, rng.nextLong())))
  }
}
