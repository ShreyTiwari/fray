package org.pastalab.fray.core.ga.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OperatorCreditTest {
  private val five = listOf("reseed", "reset", "crossover", "swap", "immigrant")

  @Test
  fun creditMovesShare() {
    val credit = OperatorCredit(five.associateWith { 0.2 }, floor = 0.05, alpha = 0.1, beta = 0.05)
    repeat(200) {
      credit.reward("reseed", 10.0, five)
      credit.reward("swap", 0.0, five)
    }
    val p = credit.probabilities(five)
    assertTrue(p.getValue("reseed") > 0.5, p.toString())
  }

  @Test
  fun noEnabledOperatorFallsBelowTheFloor() {
    val credit = OperatorCredit(five.associateWith { 0.2 }, floor = 0.05, alpha = 0.1, beta = 0.05)
    repeat(1000) { credit.reward("reseed", 10.0, five) }
    val p = credit.probabilities(five)
    five.forEach { assertTrue(p.getValue(it) >= 0.05 - 1e-12, "$it: ${p[it]}") }
    val three = listOf("reseed", "reset", "crossover")
    val q = credit.probabilities(three)
    three.forEach { assertTrue(q.getValue(it) >= 0.05 - 1e-12, "$it: ${q[it]}") }
  }

  @Test
  fun sharesSumToOne() {
    val credit =
        OperatorCredit(
            mapOf(
                "reseed" to 0.4,
                "reset" to 0.1,
                "crossover" to 0.2,
                "swap" to 0.05,
                "immigrant" to 0.25,
            ),
            floor = 0.05,
            alpha = 0.1,
            beta = 0.05,
        )
    repeat(50) { credit.reward("crossover", 3.0, five) }
    for (enabled in listOf(five, listOf("reseed", "immigrant"), listOf("reset"))) {
      assertEquals(1.0, credit.probabilities(enabled).values.sum(), 1e-9)
    }
  }
}
