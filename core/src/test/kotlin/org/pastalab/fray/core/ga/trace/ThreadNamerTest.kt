package org.pastalab.fray.core.ga.trace

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.pastalab.fray.core.ga.config.ThreadIdentity

class ThreadNamerTest {
  @Test
  fun rootIsR() {
    val t = ThreadNamer()
    t.recordParent(0, -1)
    assertEquals("r", t.pathOf(0))
  }

  @Test
  fun childrenGetSiblingOrdinalsByIndexRank() {
    val t = ThreadNamer()
    t.recordParent(0, -1)
    t.recordParent(1, 0)
    t.recordParent(2, 0)
    t.recordParent(3, 0)
    assertEquals(listOf("r.0", "r.1", "r.2"), (1..3).map { t.pathOf(it) })
  }

  @Test
  fun siblingOrdinalIsRankNotAbsoluteIndex() {
    val t = ThreadNamer()
    t.recordParent(0, -1)
    t.recordParent(5, 0)
    t.recordParent(9, 0)
    assertEquals("r.0", t.pathOf(5))
    assertEquals("r.1", t.pathOf(9))
  }

  @Test
  fun deepChainResolvesParentBeforeChild() {
    val t = ThreadNamer()
    t.recordParent(2, 1)
    t.recordParent(1, 0)
    t.recordParent(0, -1)
    assertEquals(listOf("r", "r.0", "r.0.0"), (0..2).map { t.pathOf(it) })
  }

  @Test
  fun cousinPathsAreStableWhenBirthOrderSwaps() {
    val a = ThreadNamer()
    listOf(0 to -1, 1 to 0, 2 to 0, 3 to 1, 4 to 2).forEach { (i, p) -> a.recordParent(i, p) }
    val b = ThreadNamer()
    listOf(0 to -1, 1 to 0, 2 to 0, 4 to 1, 3 to 2).forEach { (i, p) -> b.recordParent(i, p) }
    assertEquals("r.0.0", a.pathOf(3))
    assertEquals("r.1.0", a.pathOf(4))
    assertEquals(a.pathOf(3), b.pathOf(4))
    assertEquals(a.pathOf(4), b.pathOf(3))
  }

  @Test
  fun resetClearsState() {
    val t = ThreadNamer()
    t.recordParent(0, -1)
    t.recordParent(1, 0)
    assertEquals("r.0", t.pathOf(1))
    t.reset()
    t.recordParent(1, -1)
    assertEquals("r", t.pathOf(1))
  }

  @Test
  fun unknownIndexFallsBackStably() {
    val t = ThreadNamer()
    t.recordParent(0, -1)
    assertEquals("?7", t.pathOf(7))
  }

  @Test
  fun firstParentLinkWinsAndIsNotOverwritten() {
    val t = ThreadNamer()
    t.recordParent(0, -1)
    t.recordParent(1, 0)
    t.recordParent(1, 99)
    assertEquals("r.0", t.pathOf(1))
  }

  @Test
  fun parentReferencedButNeverRecordedIsTreatedAsRoot() {
    val t = ThreadNamer()
    t.recordParent(1, 0)
    assertEquals("r", t.pathOf(0))
    assertEquals("r.0", t.pathOf(1))
  }

  @Test
  fun roleReplacesDigitRuns() {
    assertEquals("pool-*-thread-*", ThreadNamer.role("pool-1-thread-3"))
    val t = ThreadNamer(ThreadIdentity.ROLE)
    val a = t.eventThread(ThreadId("r.0", ThreadNamer.role("pool-1-thread-3")))
    val b = t.eventThread(ThreadId("r.1", ThreadNamer.role("pool-1-thread-12")))
    assertEquals(a, b)
    assertNotEquals(a, t.eventThread(ThreadId("r.2", "main")))
  }

  @Test
  fun noneMergesEveryThread() {
    val t = ThreadNamer(ThreadIdentity.NONE)
    assertEquals(t.eventThread(ThreadId("r.0", "a")), t.eventThread(ThreadId("r.1", "b")))
  }

  @Test
  fun spawnPathKeepsThreadsApart() {
    val t = ThreadNamer()
    assertNotEquals(t.eventThread(ThreadId("r.0", "a")), t.eventThread(ThreadId("r.1", "a")))
  }
}
