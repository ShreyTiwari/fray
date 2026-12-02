package org.pastalab.fray.core.ga.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ParetoTest {
  /** §1.4's figure, as (progress, rarity). */
  private val figure =
      linkedMapOf(
          "a" to doubleArrayOf(0.15, 9.0),
          "b" to doubleArrayOf(0.40, 7.0),
          "c" to doubleArrayOf(0.65, 5.0),
          "d" to doubleArrayOf(0.90, 3.0),
          "e" to doubleArrayOf(0.20, 6.0),
          "f" to doubleArrayOf(0.40, 4.0),
          "g" to doubleArrayOf(0.65, 2.0),
          "h" to doubleArrayOf(0.20, 3.0),
          "i" to doubleArrayOf(0.35, 1.0),
      )

  @Test
  fun designFigure() {
    val names = figure.keys.toList()
    val ranking = Pareto.rank(figure.values.toList())
    val fronts = ranking.fronts.map { front -> front.map { names[it] }.toSet() }
    assertEquals(listOf(setOf("a", "b", "c", "d"), setOf("e", "f", "g"), setOf("h", "i")), fronts)
    assertTrue(ranking.crowding[names.indexOf("a")].isInfinite())
    assertTrue(ranking.crowding[names.indexOf("d")].isInfinite())
    assertFalse(ranking.crowding[names.indexOf("b")].isInfinite())
  }

  @Test
  fun equalVectorsDoNotDominate() {
    assertFalse(Pareto.dominates(doubleArrayOf(4.0, 1.0), doubleArrayOf(4.0, 1.0)))
  }

  @Test
  fun singleObjectiveDominanceIsNumericComparison() {
    assertTrue(Pareto.dominates(doubleArrayOf(5.0), doubleArrayOf(3.0)))
    assertFalse(Pareto.dominates(doubleArrayOf(3.0), doubleArrayOf(5.0)))
  }

  @Test
  fun scalingAnAxisLeavesRankAndCrowdingUnchanged() {
    val points = figure.values.toList()
    val scaled = points.map { doubleArrayOf(it[0] * 1000, it[1]) }
    val a = Pareto.rank(points)
    val b = Pareto.rank(scaled)
    assertEquals(a.rank.toList(), b.rank.toList())
    for (i in points.indices) assertEquals(a.crowding[i], b.crowding[i], 1e-9)
  }

  @Test
  fun crowdedComparisonPrefersTheBetterFrontThenTheLargerDistance() {
    val names = figure.keys.toList()
    val ranking = Pareto.rank(figure.values.toList())
    assertTrue(ranking.better(names.indexOf("b"), names.indexOf("e")))
    assertTrue(ranking.better(names.indexOf("a"), names.indexOf("b")))
    assertFalse(ranking.better(names.indexOf("h"), names.indexOf("f")))
  }
}
