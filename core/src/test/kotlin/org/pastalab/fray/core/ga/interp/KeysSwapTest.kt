package org.pastalab.fray.core.ga.interp

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.GenomeReader
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Resource
import org.pastalab.fray.core.ga.trace.ResourceKind
import org.pastalab.fray.core.ga.trace.Site
import org.pastalab.fray.core.ga.trace.ThreadId

class KeysSwapTest {
  private val a = ThreadId("r.0", "A")
  private val b = ThreadId("r.1", "B")
  private val lock = Resource(ResourceKind.LOCK, "L")
  private val ea = EventId(a, Site("A.run"), Op.LOCK, lock, 0)
  private val eb = EventId(b, Site("B.run"), Op.LOCK, lock, 0)

  /** Every weight 1, every stickiness e^3. */
  private val specOf: (String) -> ParamSpec? = { name ->
    val v = if (name.endsWith("logStickiness")) 3.0 else 0.0
    ParamSpec(name, v..v, v)
  }

  private fun winner(genome: Genome): ThreadId {
    val keys = Keys()
    keys.begin(GenomeReader(genome, specOf))
    return keys.choose(DecisionView(0, mapOf(a to Event(0, ea), b to Event(0, eb)), ranLast = a))
  }

  @Test
  fun swapReversesARaceWonByTheStickyThread() {
    var checked = 0
    for (seed in 0L until 200L) {
      val parent = Genome(sources = listOf(DrawSource(Scope.All, seed)))
      if (winner(parent) != a) continue
      val keys = Keys()
      keys.begin(GenomeReader(parent, specOf))
      val child =
          Keys.swap(
              parent,
              DrawKey.Event(ea),
              DrawKey.Event(eb),
              0,
              keys.factor(parent, a, true, specOf),
              keys.factor(parent, b, false, specOf),
          )
      assertEquals(b, winner(child), "seed $seed")
      checked++
    }
    assertTrue(checked > 0)
  }

  @Test
  fun swappedDrawsStayInsideTheOpenInterval() {
    val tiny =
        Genome(
            sources = listOf(DrawSource(Scope.All, 1)),
            draws = mapOf(DrawKey.Event(eb) to 1e-300),
        )
    val child = Keys.swap(tiny, DrawKey.Event(ea), DrawKey.Event(eb), 0, 1e6, 1.0)
    for (key in listOf(DrawKey.Event(ea), DrawKey.Event(eb))) {
      val u = child.draw(key)
      assertTrue(u > 0.0 && u < 1.0, "$key = $u")
    }
  }

  @Test
  fun swapReversesARaceWonByARatedStickyThread() {
    fun winner(genome: Genome): ThreadId {
      val keys = Keys()
      keys.begin(GenomeReader(genome, specOf))
      val pending = mapOf(a to Event(0, ea, rating = 0.05), b to Event(0, eb))
      return keys.choose(DecisionView(0, pending, ranLast = a))
    }
    var checked = 0
    for (seed in 0L until 200L) {
      val parent = Genome(sources = listOf(DrawSource(Scope.All, seed)))
      if (winner(parent) != a) continue
      val keys = Keys()
      keys.begin(GenomeReader(parent, specOf))
      val child =
          Keys.swap(
              parent,
              DrawKey.Event(ea),
              DrawKey.Event(eb),
              0,
              keys.factor(parent, a, true, specOf, rating = 0.05),
              keys.factor(parent, b, false, specOf),
          )
      assertEquals(b, winner(child), "seed $seed")
      checked++
    }
    assertTrue(checked > 0)
  }
}
