package org.pastalab.fray.core.ga.engine

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.pastalab.fray.core.ga.genome.Genome

class PopulationTest {
  private var nextId = 0L

  private fun individual(vararg objectives: Double) =
      Individual(nextId++, Genome(), doubleArrayOf(*objectives))

  @Test
  fun nichesSupplyCandidatesEqually() {
    val population = Population(capacity = 1000, nicheCap = 10)
    repeat(200) { population.add(individual(1.0), listOf("crowded")) }
    val lone = individual(1.0)
    population.add(lone, listOf("lone"))
    val rng = Random(7)
    val share = (1..10_000).count { population.candidate(rng) { true } === lone } / 10_000.0
    assertTrue(share in 0.47..0.53, "lone niche share $share")
  }

  @Test
  fun lastOfANicheSurvives() {
    val population = Population(capacity = 3, nicheCap = 3)
    population.add(individual(10.0), listOf("a"))
    population.add(individual(9.0), listOf("a"))
    val last = individual(1.0)
    population.add(last, listOf("b"))
    val removed = population.add(individual(5.0), listOf("a"))
    assertEquals(3, population.members.size)
    assertTrue(last in population.members)
    assertEquals(1, removed.size)
  }

  @Test
  fun nicheCapHashes() {
    val population = Population(capacity = 100, nicheCap = 4)
    val niches = (0 until 10).map { population.nicheOf(listOf("d$it")) }
    assertEquals(listOf(0, 1, 2, 3), niches.take(4))
    assertTrue(niches.all { it in 0 until 4 }, niches.toString())
  }

  @Test
  fun oneObjectiveRanksByScore() {
    val population = Population(capacity = 10, nicheCap = 1)
    val low = individual(1.0)
    val high = individual(3.0)
    val middle = individual(2.0)
    listOf(low, high, middle).forEach { population.add(it, listOf("n")) }
    assertEquals(listOf(0, 1, 2), listOf(high, middle, low).map { it.rank })
    val rng = Random(3)
    val wins = (1..9000).groupingBy { population.tournament(rng) { true } }.eachCount()
    assertTrue(wins.getValue(high) > wins.getValue(middle), wins.values.toString())
    assertTrue(wins.getValue(middle) > wins.getValue(low), wins.values.toString())
    assertSame(high, population.best(1).single())
  }
}
