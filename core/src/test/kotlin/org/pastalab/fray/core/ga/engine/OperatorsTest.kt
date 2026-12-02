package org.pastalab.fray.core.ga.engine

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.pastalab.fray.core.ga.eval.Attribution
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.interp.Keys
import org.pastalab.fray.core.ga.interp.ParamSpec
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Resource
import org.pastalab.fray.core.ga.trace.ResourceKind
import org.pastalab.fray.core.ga.trace.Site
import org.pastalab.fray.core.ga.trace.ThreadId

class OperatorsTest {
  private val specs = mapOf("g" to ParamSpec("g", 0.0..10.0, 5.0))
  private var nextId = 0L

  private fun individual(genome: Genome, record: RunRecord = RunRecord()) =
      Individual(nextId++, genome, doubleArrayOf(0.0), record)

  private fun event(thread: String, resource: String, k: Int = 0) =
      EventId(
          ThreadId(thread, thread),
          Site("S.run"),
          Op.WRITE,
          Resource(ResourceKind.FIELD, resource),
          k,
      )

  @Test
  fun reseedKeepsGenesAndDropsDraws() {
    val parent =
        Genome(
            params = mapOf("g" to 5.0),
            sources = listOf(DrawSource(Scope.All, 1)),
            draws = mapOf(DrawKey.Position(0) to 0.3),
        )
    val fixed = Reseed(0.0) { specs }.apply(listOf(individual(parent)), Random(1))
    assertEquals(mapOf("g" to 5.0), fixed.params)
    assertTrue(fixed.draws.isEmpty() && fixed.pinned.isEmpty())
    assertEquals(1, fixed.sources.size)
    assertNotEquals(1L, fixed.sources.single().seed)
    val moved = Reseed(0.1) { specs }.apply(listOf(individual(parent)), Random(1))
    assertTrue(moved.params.getValue("g") in 0.0..10.0)
    assertNotEquals(5.0, moved.params.getValue("g"))
  }

  @Test
  fun reseedRefusesPinnedParents() {
    val pinned =
        Genome(draws = mapOf(DrawKey.Position(0) to 0.5), pinned = setOf(DrawKey.Position(0)))
    val reseed = Reseed(0.1) { specs }
    assertTrue(OperatorInput.UNPINNED_PARENT in reseed.needs)
    assertFailsWith<IllegalArgumentException> {
      reseed.apply(listOf(individual(pinned)), Random(1))
    }
  }

  @Test
  fun resetChangesTwoConsultedDraws() {
    val consulted =
        listOf(listOf(DrawKey.Position(0), DrawKey.Position(1)), listOf(DrawKey.Position(2)))
    val parent = Genome(sources = listOf(DrawSource(Scope.All, 4)))
    val child =
        Reset(2, emptyList()) { 1 }
            .apply(listOf(individual(parent, RunRecord(consulted = consulted))), Random(5))
    assertEquals(2, child.draws.size)
    assertTrue(consulted.flatten().containsAll(child.draws.keys), child.draws.keys.toString())
    child.draws.forEach { (k, v) -> assertNotEquals(parent.draw(k), v) }
    assertEquals(parent.sources, child.sources)
  }

  @Test
  fun crossoverByResourceTakesOneParentsDrawsThere() {
    val x = listOf(event("r.0", "X"), event("r.1", "X", 1))
    val y = listOf(event("r.0", "Y"), event("r.1", "Y", 1))
    val a =
        Genome(
            sources = listOf(DrawSource(Scope.All, 11)),
            draws = mapOf(DrawKey.Event(x[0]) to 0.1),
        )
    val b =
        Genome(
            sources = listOf(DrawSource(Scope.All, 22)),
            draws = mapOf(DrawKey.Event(y[0]) to 0.9),
        )
    val used = RunRecord(consulted = listOf((x + y).map { DrawKey.Event(it) }))
    val child =
        Crossover { specs }
            .child(
                individual(a, used),
                individual(b, used),
                Scope.Events(resource = "X"),
                Random(3),
            )
    for (id in x) assertEquals(a.draw(DrawKey.Event(id)), child.draw(DrawKey.Event(id)))
    for (id in y) assertEquals(b.draw(DrawKey.Event(id)), child.draw(DrawKey.Event(id)))
    assertEquals(b.draw(DrawKey.Named("rt", 0)), child.draw(DrawKey.Named("rt", 0)))
    assertEquals(4, child.draws.size)
    assertEquals(b.sources, child.sources)
  }

  @Test
  fun crossoverTakesGenesFromTheUnpinnedParent() {
    val pinned =
        Genome(
            params = mapOf("g" to 1.0),
            sources = listOf(DrawSource(Scope.All, 0)),
            draws = mapOf(DrawKey.Position(0) to 0.5),
            pinned = setOf(DrawKey.Position(0)),
        )
    val free = Genome(params = mapOf("g" to 9.0), sources = listOf(DrawSource(Scope.All, 1)))
    repeat(20) { seed ->
      val rng = Random(seed.toLong())
      assertEquals(
          mapOf("g" to 9.0),
          Crossover { specs }
              .child(individual(pinned), individual(free), Scope.Positions(0, 5), rng)
              .params,
      )
      assertEquals(
          mapOf("g" to 9.0),
          Crossover { specs }
              .child(individual(free), individual(pinned), Scope.Positions(0, 5), rng)
              .params,
      )
    }
  }

  @Test
  fun resetKeepsOnlyDrawsTheParentUsed() {
    val consulted = listOf(listOf(DrawKey.Position(0), DrawKey.Position(1)))
    val parent =
        Genome(
            sources = listOf(DrawSource(Scope.All, 4)),
            draws = mapOf(DrawKey.Position(0) to 0.3, DrawKey.Position(9) to 0.7),
        )
    val child =
        Reset(1, emptyList()) { 1 }
            .apply(listOf(individual(parent, RunRecord(consulted = consulted))), Random(5))
    assertTrue(DrawKey.Position(9) !in child.draws, child.draws.toString())
    assertTrue(child.draws.keys.all { it in consulted.flatten() }, child.draws.toString())
  }

  @Test
  fun crossoverKeepsTheGateDrawsOfDecisionsInsideItsScope() {
    val x = DrawKey.Event(event("r.0", "X"))
    val y = DrawKey.Event(event("r.1", "Y"))
    val gate0 = DrawKey.Named("gate", 0)
    val gate1 = DrawKey.Named("gate", 1)
    val used = RunRecord(consulted = listOf(listOf(x, gate0), listOf(y, gate1)))
    val a = Genome(sources = listOf(DrawSource(Scope.All, 11)))
    val b = Genome(sources = listOf(DrawSource(Scope.All, 22)))
    val child =
        Crossover { specs }
            .child(
                individual(a, used),
                individual(b, used),
                Scope.Events(resource = "X"),
                Random(3),
            )
    assertEquals(a.draw(gate0), child.draw(gate0))
    assertEquals(b.draw(gate1), child.draw(gate1))
  }

  /** One `Position` draw per decision, as the adapters consult them. */
  private val decisions = (0 until 30).map { listOf<DrawKey>(DrawKey.Position(it)) }

  private fun missedAt(step: Int) =
      Attribution("lost_update", 1L, Event(step, event("r.0", "X")), step)

  @Test
  fun resetAimsAtAnUnsatisfiedConstraint() {
    val parent = Genome(sources = listOf(DrawSource(Scope.All, 4)))
    val record = RunRecord(consulted = decisions, missed = listOf(missedAt(7)))
    repeat(10) { seed ->
      val child =
          Reset(1, emptyList()) { 0 }
              .apply(listOf(individual(parent, record)), Random(seed.toLong()))
      assertEquals(setOf<DrawKey>(DrawKey.Position(7)), child.draws.keys)
    }
  }

  @Test
  fun resetAimsNearTheFrontier() {
    val parent = Genome(sources = listOf(DrawSource(Scope.All, 4)))
    val record = RunRecord(consulted = decisions, values = mapOf("w.frontier_step" to 20.0))
    val near = (20 until 23).map { DrawKey.Position(it) }.toSet()
    repeat(10) { seed ->
      val child =
          Reset(2, emptyList(), frontierWindow = 3) { 0 }
              .apply(listOf(individual(parent, record)), Random(seed.toLong()))
      assertEquals(2, child.draws.size)
      assertTrue(near.containsAll(child.draws.keys), child.draws.keys.toString())
    }
  }

  @Test
  fun swapAimsAtAnUnsatisfiedConstraint() {
    val keys = (0 until 4).map { DrawKey.Event(event("r.${it % 2}", "X", it / 2)) }
    val t0 = ThreadId("r.0", "r.0")
    val t1 = ThreadId("r.1", "r.1")
    val early = Race(3, keys[0], t0, keys[1], t1)
    val late = Race(7, keys[2], t0, keys[3], t1)
    val consulted =
        (0 until 10).map { d ->
          if (d == 3) keys.take(2) else if (d == 7) keys.drop(2) else emptyList()
        }
    val record =
        RunRecord(consulted = consulted, races = listOf(early, late), missed = listOf(missedAt(7)))
    val parent = Genome(sources = listOf(DrawSource(Scope.All, 4)))
    repeat(10) { seed ->
      val child = Swap(Keys()).apply(listOf(individual(parent, record)), Random(seed.toLong()))
      assertEquals(keys.drop(2).toSet<DrawKey>(), child.draws.keys)
    }
  }
}
