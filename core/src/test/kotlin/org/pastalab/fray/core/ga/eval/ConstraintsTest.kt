package org.pastalab.fray.core.ga.eval

import java.util.IdentityHashMap
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.pastalab.fray.core.concurrency.operations.MemoryOperation
import org.pastalab.fray.core.concurrency.operations.Operation
import org.pastalab.fray.core.ga.config.ConstraintConfig
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.config.EventPattern
import org.pastalab.fray.core.ga.config.Role
import org.pastalab.fray.core.ga.trace.Decision
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.Resource
import org.pastalab.fray.core.ga.trace.ResourceKind
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.Site
import org.pastalab.fray.core.ga.trace.ThreadId
import org.pastalab.fray.runtime.MemoryOpType

class ConstraintsTest {
  private val balance = Resource(ResourceKind.FIELD, "Account#balance")
  private val logger = Resource(ResourceKind.MONITOR, "logger")
  private val r1 = ThreadId("r.1", "r.1")
  private val r2 = ThreadId("r.2", "r.2")

  private fun id(t: ThreadId, site: String, op: Op, resource: Resource = balance) =
      EventId(t, Site(site), op, resource, 0)

  private val depositRead = id(r1, "Account.deposit", Op.READ)
  private val depositWrite = id(r1, "Account.deposit", Op.WRITE)
  private val withdrawRead = id(r2, "Account.withdraw", Op.READ)
  private val withdrawWrite = id(r2, "Account.withdraw", Op.WRITE)

  private fun op(id: EventId): Operation =
      MemoryOperation(
          id.resource!!.name.hashCode(),
          if (id.op == Op.WRITE) MemoryOpType.MEMORY_WRITE else MemoryOpType.MEMORY_READ,
      )

  /**
   * A trace from step [first]: each entry is a decision's pending events (by thread) and the thread
   * chosen; the chosen event runs at that step.
   */
  private fun trace(first: Int, vararg steps: Pair<Map<ThreadId, EventId>, ThreadId>): RunTrace {
    val operations = IdentityHashMap<Event, Operation?>()
    val decisions =
        (0 until first).map { Decision(it, emptyMap(), r1, false) } +
            steps.mapIndexed { i, (pending, chosen) ->
              Decision(
                  first + i,
                  pending.mapValues { (_, e) ->
                    Event(first + i, e).also { operations[it] = op(e) }
                  },
                  chosen,
                  false,
              )
            }
    val events =
        decisions.drop(first).map { d ->
          d.pending.getValue(d.chosen).also { operations[it] = op(it.id) }
        }
    return RunTrace(decisions, events, emptyList(), emptyList(), null, Outcome.Pass, operations)
  }

  private fun pattern(e: EventId) =
      EventPattern(e.thread.spawnPath, e.site.method, e.op, e.resource!!.name)

  private val constraints =
      Constraints(
          EvaluatorConfig(
              "lost_update",
              "constraints",
              role = Role.OBJECTIVE,
              constraints =
                  mapOf(
                      "c1" to ConstraintConfig(pattern(depositRead), pattern(withdrawWrite)),
                      "c2" to ConstraintConfig(pattern(withdrawRead), pattern(depositWrite)),
                  ),
          )
      )

  /** §4.3's four steps: deposit reads, withdraw reads and writes, deposit writes. */
  private val designTrace =
      trace(
          17,
          mapOf(r1 to depositRead, r2 to withdrawRead) to r1,
          mapOf(r1 to depositWrite, r2 to withdrawRead) to r2,
          mapOf(r1 to depositWrite, r2 to withdrawWrite) to r2,
          mapOf(r1 to depositWrite) to r1,
      )

  private class View(val means: Map<String, Double>) : CampaignView {
    override val runs = 200

    override fun runsWith(feature: Long) = 0

    override fun mean(value: String, lastRuns: Int) = means[value] ?: 0.0
  }

  @Test
  fun designExample() {
    val x = constraints.extract(designTrace)
    assertEquals(mapOf("sat.c1" to 1.0, "sat.c2" to 1.0), x.values)
    assertEquals(18, x.decidedAt[Constraints.feature("c2")])
    assertFalse(Constraints.feature("c1") in x.decidedAt)
  }

  @Test
  fun anUnsatisfiedConstraintPointsAtTheDecisionThatReversedIt() {
    // Deposit reads and writes before withdraw reads: c2 is violated at step 18.
    val x =
        constraints.extract(
            trace(
                17,
                mapOf(r1 to depositRead, r2 to withdrawRead) to r1,
                mapOf(r1 to depositWrite, r2 to withdrawRead) to r1,
                mapOf(r2 to withdrawRead) to r2,
                mapOf(r2 to withdrawWrite) to r2,
            )
        )
    assertEquals(0.0, x.values["sat.c2"])
    assertFalse(Constraints.feature("c2") in x.features)
    assertEquals(18, x.decidedAt[Constraints.feature("c2")])
  }

  @Test
  fun commonConstraintsStopCounting() {
    val view = View(mapOf("sat.c1" to 1.0, "sat.c2" to 0.25))
    val floor = 0.01
    fun score(c1: Double, c2: Double) =
        constraints
            .score(Extracted(values = mapOf("sat.c1" to c1, "sat.c2" to c2)), view)
            .getValue("satisfied")
    assertEquals(floor / (floor + ln(4.0)), score(1.0, 0.0), 1e-9)
    assertEquals(ln(4.0) / (floor + ln(4.0)), score(0.0, 1.0), 1e-9)
    // A constraint no run in the window satisfied weighs as if one had: −ln(1/200).
    val never = View(mapOf("sat.c1" to 1.0, "sat.c2" to 0.0))
    assertEquals(
        ln(200.0) / (floor + ln(200.0)),
        constraints
            .score(Extracted(values = mapOf("sat.c1" to 0.0, "sat.c2" to 1.0)), never)
            .getValue("satisfied"),
        1e-9,
    )
  }

  @Test
  fun survivesShiftedSteps() {
    // §4.2: the patch adds a logger lock to withdraw, which shifts every later step.
    val lock = id(r2, "Account.withdraw", Op.LOCK, logger)
    val unlock = id(r2, "Account.withdraw", Op.UNLOCK, logger)
    val patched =
        trace(
            17,
            mapOf(r1 to depositRead, r2 to lock) to r1,
            mapOf(r1 to depositWrite, r2 to lock) to r2,
            mapOf(r1 to depositWrite, r2 to unlock) to r2,
            mapOf(r1 to depositWrite, r2 to withdrawRead) to r2,
            mapOf(r1 to depositWrite, r2 to withdrawWrite) to r2,
            mapOf(r1 to depositWrite) to r1,
        )
    val view = View(mapOf("sat.c1" to 0.5, "sat.c2" to 0.1))
    val recorded = constraints.extract(designTrace)
    val shifted = constraints.extract(patched)
    assertEquals(recorded.values, shifted.values)
    assertEquals(constraints.score(recorded, view), constraints.score(shifted, view))
  }

  @Test
  fun fromFailureKeepsTheOrdersOnTheFailingThreadsResources() {
    val main = ThreadId("r", "r")
    val other = Resource(ResourceKind.FIELD, "Account#other")
    // Thread start-up runs with no program frame: neither the failing thread's own events nor
    // either end of a constraint.
    val thread = Resource(ResourceKind.MONITOR, "java.lang.Thread")
    val events =
        listOf(
            id(main, "(no method outside Fray)", Op.WRITE, other),
            id(r1, "(no method outside Fray)", Op.WRITE, thread),
            id(main, "Main.main", Op.WRITE, thread),
            id(main, "Main.main", Op.WRITE),
            depositRead,
            withdrawRead,
            depositWrite,
            withdrawWrite,
            id(r1, "Account.deposit", Op.WRITE, other),
            id(r2, "Account.withdraw", Op.READ, other),
            id(main, "Main.main", Op.READ),
        )
    val operations = IdentityHashMap<Event, Operation?>()
    val list = events.mapIndexed { i, e -> Event(i, e).also { operations[it] = op(e) } }
    fun failed(failing: ThreadId?) =
        RunTrace(
            emptyList(),
            list,
            emptyList(),
            emptyList(),
            null,
            Outcome.Bug("AssertionError at Main.main"),
            operations,
            failing = failing,
        )
    val extracted = Constraints.fromFailure(failed(main), lastEvents = 10, max = 3)
    assertEquals(
        mapOf(
            "c1" to ConstraintConfig(full(withdrawRead), full(depositWrite)),
            "c2" to ConstraintConfig(full(depositWrite), full(withdrawWrite)),
            "c3" to ConstraintConfig(full(withdrawWrite), full(events.last())),
        ),
        extracted,
    )
    val all = Constraints.fromFailure(failed(main), lastEvents = 10, max = 50)
    assertEquals(5, all.size, all.toString())
    assertEquals(emptyMap(), Constraints.fromFailure(failed(null), 10, 50))
  }

  @Test
  fun shortNamesMatchAsDottedSuffixes() {
    val id =
        EventId(
            r1,
            Site("ados.bank.Account.deposit"),
            Op.READ,
            Resource(ResourceKind.FIELD, "ados.bank.Account#balance"),
            0,
        )
    assertTrue(
        Constraints.matches(
            EventPattern(site = "Account.deposit", resource = "Account#balance"),
            id,
        )
    )
    assertTrue(Constraints.matches(EventPattern(site = "ados.bank.Account.deposit"), id))
    assertFalse(Constraints.matches(EventPattern(site = "count.deposit"), id))
    assertFalse(Constraints.matches(EventPattern(resource = "ount#balance"), id))
  }

  @Test
  fun patternsThatMatchOneEventAreNeverSatisfiedNorAimedAt() {
    val same =
        Constraints(
            EvaluatorConfig(
                "same",
                "constraints",
                role = Role.OBJECTIVE,
                constraints =
                    mapOf("c1" to ConstraintConfig(pattern(depositRead), pattern(depositRead))),
            )
        )
    val x = same.extract(designTrace)
    assertEquals(0.0, x.values["sat.c1"])
    assertTrue(x.decidedAt.isEmpty())
  }

  @Test
  fun withoutSitesExtractedPatternsLeaveTheSiteOut() {
    val main = ThreadId("r", "r")
    val w = EventId(main, Site(""), Op.WRITE, balance, 0)
    val r = EventId(r1, Site(""), Op.READ, balance, 0)
    val operations = IdentityHashMap<Event, Operation?>()
    val list =
        listOf(w, r, w.copy(k = 1)).mapIndexed { i, e ->
          Event(i, e).also { operations[it] = op(e) }
        }
    val trace =
        RunTrace(
            emptyList(),
            list,
            emptyList(),
            emptyList(),
            null,
            Outcome.Bug("AssertionError"),
            operations,
            failing = main,
        )
    val extracted = Constraints.fromFailure(trace, 10, 50)
    assertEquals(2, extracted.size)
    assertTrue(
        extracted.values.all { it.before.site == null && it.after.site == null },
        extracted.toString(),
    )
  }

  private fun full(e: EventId) =
      EventPattern(e.thread.spawnPath, e.site.method, e.op, e.resource!!.name, e.k)
}
