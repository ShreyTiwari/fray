package org.pastalab.fray.core.ga.genome

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Resource
import org.pastalab.fray.core.ga.trace.ResourceKind
import org.pastalab.fray.core.ga.trace.Site
import org.pastalab.fray.core.ga.trace.ThreadId

class GenomeTest {
  private val event =
      EventId(
          ThreadId("r.1", "Thread-*"),
          Site("com.example.Account.withdraw"),
          Op.WRITE,
          Resource(ResourceKind.FIELD, "com.example.Account#balance"),
          2,
      )

  private fun genome(vararg sources: DrawSource, draws: Map<DrawKey, Double> = emptyMap()) =
      Genome(sources = sources.toList(), draws = draws)

  @Test
  fun unsetDrawIsAFunctionOfSeedAndKey() {
    val a = genome(DrawSource(Scope.All, 7))
    val b = genome(DrawSource(Scope.All, 7))
    val c = genome(DrawSource(Scope.All, 8))
    val keys = listOf(DrawKey.Position(3), DrawKey.Event(event), DrawKey.Named("eps", 4))
    for (key in keys) {
      assertEquals(a.draw(key), b.draw(key))
      assertNotEquals(a.draw(key), c.draw(key))
    }
    assertNotEquals(a.draw(DrawKey.Position(3)), a.draw(DrawKey.Position(4)))
    assertNotEquals(a.draw(DrawKey.Event(event)), a.draw(DrawKey.Event(event, attempt = 1)))
    assertNotEquals(a.draw(DrawKey.Named("eps", 4)), a.draw(DrawKey.Named("gate", 4)))
  }

  @Test
  fun explicitDrawWins() {
    val key = DrawKey.Position(5)
    val g = genome(DrawSource(Scope.All, 7), draws = mapOf(key to 0.25))
    assertEquals(0.25, g.draw(key))
    assertEquals(
        genome(DrawSource(Scope.All, 7)).draw(DrawKey.Position(6)),
        g.draw(DrawKey.Position(6)),
    )
  }

  @Test
  fun firstMatchingSourceSupplies() {
    val g = genome(DrawSource(Scope.Positions(0, 10), 1), DrawSource(Scope.All, 2))
    val only1 = genome(DrawSource(Scope.All, 1))
    val only2 = genome(DrawSource(Scope.All, 2))
    assertEquals(only1.draw(DrawKey.Position(9)), g.draw(DrawKey.Position(9)))
    assertEquals(only2.draw(DrawKey.Position(10)), g.draw(DrawKey.Position(10)))
    assertEquals(only2.draw(DrawKey.Event(event)), g.draw(DrawKey.Event(event)))
  }

  @Test
  fun jsonRoundTrip() {
    val g =
        Genome(
            params = mapOf("depth" to 4.0),
            sources = listOf(DrawSource(Scope.Named("eps"), 3), DrawSource(Scope.All, 9)),
            draws = mapOf(DrawKey.Event(event, 1) to 0.5, DrawKey.Position(2) to 0.75),
            pinned = setOf(DrawKey.Event(event, 1)),
        )
    assertEquals(g, Genome.fromJson(g.toJson()))
  }

  @Test
  fun goldenDraws() {
    val g = genome(DrawSource(Scope.All, 7))
    assertEquals(GOLDEN_POSITION, g.draw(DrawKey.Position(0)))
    assertEquals(GOLDEN_EVENT, g.draw(DrawKey.Event(event)))
    assertEquals(GOLDEN_NAMED, g.draw(DrawKey.Named("rt", 3)))
  }

  @Test
  fun drawsStayInsideTheOpenInterval() {
    val g = genome(DrawSource(Scope.All, 7))
    for (i in 0 until 1_000_000) {
      val u = g.draw(DrawKey.Position(i))
      assertTrue(u > 0.0 && u < 1.0, "draw $i = $u")
    }
  }

  @Test
  fun unitStaysInsideTheOpenIntervalAtTheExtremes() {
    assertTrue(Draws.unit(-1L) < 1.0, "all bits set: ${Draws.unit(-1L)}")
    assertTrue(Draws.unit(0L) > 0.0)
  }

  companion object {
    const val GOLDEN_POSITION = 0.8695176090252216
    const val GOLDEN_EVENT = 0.30236357825149074
    const val GOLDEN_NAMED = 0.20945238724567516
  }
}
