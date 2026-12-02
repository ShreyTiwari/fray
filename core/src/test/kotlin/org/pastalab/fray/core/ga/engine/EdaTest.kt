package org.pastalab.fray.core.ga.engine

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.interp.ParamSpec

class EdaTest {
  private val specs = mapOf("g" to ParamSpec("g", 0.0..1.0, 0.5))
  private var nextId = 0L

  private fun individual(score: Double, g: Double, pinned: Boolean = false): Individual {
    val genome =
        if (pinned) {
          Genome(
              params = mapOf("g" to g),
              draws = mapOf(DrawKey.Position(0) to 0.5),
              pinned = setOf(DrawKey.Position(0)),
          )
        } else {
          Genome(params = mapOf("g" to g))
        }
    return Individual(nextId++, genome, doubleArrayOf(score))
  }

  private fun meanSampled(eda: Eda): Double {
    val rng = Random(1)
    return (1..1000).map { eda.apply(emptyList(), rng).params.getValue("g") }.average()
  }

  @Test
  fun refitFollowsTheTopFraction() {
    val population = Population(capacity = 100, nicheCap = 10)
    population.add(individual(10.0, 0.9), listOf("n"))
    population.add(individual(9.0, 0.9), listOf("n"))
    repeat(8) { population.add(individual(it.toDouble(), 0.1), listOf("n")) }
    val eda = Eda(0.2) { specs }
    eda.refit(population)
    assertEquals(0.9, meanSampled(eda), 1e-9)
  }

  @Test
  fun ignoresPinnedIndividuals() {
    val population = Population(capacity = 100, nicheCap = 10)
    repeat(3) { population.add(individual(100.0 + it, 0.0, pinned = true), listOf("n")) }
    population.add(individual(10.0, 0.9), listOf("n"))
    repeat(4) { population.add(individual(it.toDouble(), 0.1), listOf("n")) }
    val eda = Eda(0.2) { specs }
    eda.refit(population)
    assertEquals(0.9, meanSampled(eda), 1e-9)
  }
}
