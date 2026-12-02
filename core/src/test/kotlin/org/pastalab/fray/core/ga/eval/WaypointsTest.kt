package org.pastalab.fray.core.ga.eval

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.config.Role
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.ThreadId
import org.pastalab.fray.core.ga.trace.Waypoint

class WaypointsTest {
  private val t = ThreadId("r.0", "r.0")

  private fun trace(vararg waypoints: Pair<Int, String>) =
      RunTrace(
          emptyList(),
          emptyList(),
          emptyList(),
          waypoints.map { (step, name) -> Waypoint(step, t, name) },
          null,
          Outcome.Pass,
      )

  private fun waypoints(vararg names: String) =
      Waypoints(
          EvaluatorConfig("w", "waypoints", role = Role.OBJECTIVE, waypoints = names.toList())
      )

  private object NoCampaign : CampaignView {
    override val runs = 0

    override fun runsWith(feature: Long) = 0

    override fun mean(value: String, lastRuns: Int) = 0.0
  }

  @Test
  fun longestPrefixInOrderAndItsFrontier() {
    val w = waypoints("a", "b", "c", "d")
    val x = w.extract(trace(3 to "a", 5 to "x", 7 to "b", 9 to "a", 12 to "c"))
    assertEquals(mapOf("reached" to 3.0, "frontier_step" to 12.0), x.values)
    assertEquals(mapOf("progress" to 0.75), w.score(x, NoCampaign))
  }

  @Test
  fun waypointsOutOfOrderDoNotCount() {
    val x = waypoints("b", "a").extract(trace(3 to "a", 7 to "b", 9 to "a"))
    assertEquals(mapOf("reached" to 2.0, "frontier_step" to 9.0), x.values)
  }

  @Test
  fun noWaypointReachedHasNoFrontier() {
    val w = waypoints("a")
    val x = w.extract(trace(4 to "b"))
    assertEquals(0.0, x.values["reached"])
    assertFalse("frontier_step" in x.values)
    assertEquals(mapOf("progress" to 0.0), w.score(x, NoCampaign))
  }
}
