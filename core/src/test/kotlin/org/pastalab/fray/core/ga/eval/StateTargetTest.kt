package org.pastalab.fray.core.ga.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.config.Role
import org.pastalab.fray.core.ga.trace.Observation
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.ThreadId

class StateTargetTest {
  private val t = ThreadId("r.0", "r.0")

  private fun trace(vararg observations: Triple<Int, String, Long>) =
      RunTrace(
          emptyList(),
          emptyList(),
          observations.map { (step, key, value) -> Observation(step, t, key, value) },
          emptyList(),
          null,
          Outcome.Pass,
      )

  private val target =
      StateTarget(
          EvaluatorConfig(
              "s",
              "state_target",
              key = "x",
              role = Role.OBJECTIVE,
              target = 10.0,
              scale = 20.0,
          )
      )

  private object NoCampaign : CampaignView {
    override val runs = 0

    override fun runsWith(feature: Long) = 0

    override fun mean(value: String, lastRuns: Int) = 0.0
  }

  @Test
  fun closestValueAndWhereItWasFirstReached() {
    val x =
        target.extract(
            trace(
                Triple(1, "x", 2),
                Triple(2, "y", 10),
                Triple(4, "x", 7),
                Triple(6, "x", 13),
                Triple(8, "x", 7),
            )
        )
    assertEquals(mapOf("distance" to 3.0, "frontier_step" to 4.0), x.values)
    assertEquals(0.85, target.score(x, NoCampaign).getValue("closeness"), 1e-9)
  }

  @Test
  fun farOrMissingValuesScoreZero() {
    val far = target.extract(trace(Triple(1, "x", 100)))
    assertEquals(0.0, target.score(far, NoCampaign).getValue("closeness"))
    val none = target.extract(trace(Triple(1, "y", 10)))
    assertFalse("frontier_step" in none.values)
    assertEquals(0.0, target.score(none, NoCampaign).getValue("closeness"))
  }
}
