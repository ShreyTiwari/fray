package org.pastalab.fray.core.ga.interp

import kotlin.test.Test
import kotlin.test.assertTrue
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.trace.Decision
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.Site
import org.pastalab.fray.core.ga.trace.ThreadId

class KeysImportTest {
  private val a = ThreadId("r.0", "A")
  private val b = ThreadId("r.1", "B")
  private val wait = EventId(a, Site("W.run"), Op.WAIT, null, 0)
  private val write = EventId(b, Site("B.run"), Op.WRITE, null, 0)

  @Test
  fun anEventPendingAgainAfterItsLastSchedulingIsPinned() {
    // a's WAIT runs at decision 0, is woken, and is pending again at decision 1 under the same
    // id; b runs, and the run ends before a's WAIT is scheduled again.
    val trace =
        RunTrace(
            decisions =
                listOf(
                    Decision(0, mapOf(a to Event(0, wait), b to Event(0, write)), a, false),
                    Decision(1, mapOf(a to Event(1, wait), b to Event(1, write)), b, true),
                ),
            events = listOf(Event(0, wait), Event(1, write)),
            observations = emptyList(),
            waypoints = emptyList(),
            outcome = Outcome.Deadlock,
            schedule = listOf(wait, write),
        )
    val genome = Keys().importRun(trace)
    assertTrue(DrawKey.Event(wait, 1) in genome.pinned, genome.pinned.toString())
    assertTrue(genome.draw(DrawKey.Event(wait, 1)) > genome.draw(DrawKey.Event(write, 0)))
  }
}
