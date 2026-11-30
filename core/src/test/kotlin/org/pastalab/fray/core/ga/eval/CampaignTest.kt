package org.pastalab.fray.core.ga.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.config.Role
import org.pastalab.fray.core.ga.trace.Observation
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.ThreadId

class CampaignTest {
  private fun state(name: String, score: String = "rarity") =
      Coverage(
          EvaluatorConfig(
              name,
              "coverage",
              kind = "state",
              key = "x",
              role = Role.OBJECTIVE,
              score = score,
          )
      )

  private fun campaign() = Campaign(mapOf("r" to state("r"), "n" to state("n", "novelty")))

  private fun run(vararg values: Long) =
      RunTrace(
          emptyList(),
          emptyList(),
          values.map { Observation(0, ThreadId("r", "main"), "x", it) },
          emptyList(),
          null,
          Outcome.Pass,
      )

  @Test
  fun rarityAndNovelty() {
    val c = campaign()
    val first = c.add(run(1, 2), keep = true)
    assertEquals(2.0, first.scores["n.novelty"])
    c.add(run(1))
    c.add(run(1, 3))
    assertEquals(
        1.0 / 3 + 1,
        c.rescore(listOf(first.runId)).getValue(first.runId).getValue("r.rarity"),
        1e-9,
    )
  }

  @Test
  fun rescoreFollowsTheCampaign() {
    val c = campaign()
    val old = c.add(run(1, 2), keep = true)
    assertEquals(2.0, old.scores["r.rarity"])
    repeat(3) { c.add(run(1, 2)) }
    assertEquals(0.5, c.rescore(listOf(old.runId)).getValue(old.runId).getValue("r.rarity"), 1e-9)
  }

  @Test
  fun statusRules() {
    fun statusOf(runFor: (Int) -> RunTrace): FeatureStatus {
      val c = campaign()
      repeat(200) { c.add(runFor(it)) }
      return c.status("r")
    }
    assertEquals(FeatureStatus.SATURATED, statusOf { run(1, 2, 3) })
    assertEquals(FeatureStatus.TOO_FINE, statusOf { if (it < 190) run(it.toLong()) else run(0) })
    assertEquals(
        FeatureStatus.INFORMATIVE,
        statusOf { if (it % 2 == 0) run(it.toLong()) else run(0) },
    )
    assertEquals(FeatureStatus.NO_FEATURES, statusOf { run() })
  }

  @Test
  fun chao2() {
    val c = campaign()
    listOf(
            listOf(1L, 5, 7, 8, 9, 10),
            listOf(2L, 5, 6, 7, 8, 9, 10),
            listOf(3L, 6, 7, 8, 9, 10),
            listOf(4L),
        )
        .forEach { c.add(run(*it.toLongArray())) }
    assertEquals(10, c.features("r"))
    assertEquals(14.0, c.chao2("r"), 1e-9)
  }

  @Test
  fun minhashOfEqualSetsIsEqual() {
    val c = campaign()
    val a = c.add(run(1, 2, 3), keep = true)
    val b = c.add(run(3, 2, 1), keep = true)
    assertEquals(c.minhash(a.runId, "r"), c.minhash(b.runId, "r"))
    assertTrue(c.minhash(a.runId, "r") != 0L)
  }
}
