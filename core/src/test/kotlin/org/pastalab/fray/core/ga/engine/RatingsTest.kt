package org.pastalab.fray.core.ga.engine

import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RatingsTest {
  /** The example config in the deprioritize skill's reference.md. */
  private val example =
      """
      # Deprioritization config for com.example.cache
      # Workloads: com.example.CacheTest#testConcurrentPut, com.example.CacheStress
      # Profiling: 4 rounds of 100 iterations each, random scheduler, -m
      # Number: confidence that switches in the method can be made rarer without hiding a real bug

      # Statistics

      com.example.CacheStats.recordHit                 0.93
          # increments a hit counter that only a getter reads

      com.example.CacheStats.recordLoadTime            0.87
          # adds a timing sample to a buffer read only for reporting

      # Logging and test framework

      com.example.Logger.append                        0.96
          # appends to a log that the program never reads back

      com.example.CacheTest.awaitWorkersQuietly        0.72
          # polls a completion flag after the workers have stopped touching the cache

      # Configuration

      com.example.Cache.getMaxEntries                  0.38
          # reads a limit set before the threads start; put reaches other points between the same steps
      """
          .trimIndent()

  @Test
  fun conversion() {
    val ratings = Ratings(mapOf("m" to 0.95), floor = 0.01)
    assertEquals(0.05, ratings.rating("m"), 1e-12)
    assertEquals(0.0595, ratings.switchWeight(ratings.rating("m")), 1e-12)
    assertEquals(16.8, Ratings.stickiness(1.0, 0.0595), 0.01)
  }

  @Test
  fun fileFormat() {
    val ratings = Ratings.parse(example, floor = 0.01)
    assertEquals(
        mapOf(
            "com.example.CacheStats.recordHit" to 0.93,
            "com.example.CacheStats.recordLoadTime" to 0.87,
            "com.example.Logger.append" to 0.96,
            "com.example.CacheTest.awaitWorkersQuietly" to 0.72,
            "com.example.Cache.getMaxEntries" to 0.38,
        ),
        ratings.confidence,
    )
  }

  /**
   * The random interpreter behind the gate: keep the last thread, or pick one of three uniformly.
   */
  private fun switchRate(s: Double, decisions: Int): Double {
    val rng = Random(11)
    var switches = 0
    repeat(decisions) {
      val kept = Ratings.keeps(rng.nextDouble(), s)
      if (!kept && rng.nextInt(3) != 0) switches++
    }
    return switches.toDouble() / decisions
  }

  @Test
  fun gateSwitchRate() {
    val rate = switchRate(0.06, 20_000)
    assertTrue(rate in 0.03..0.05, "switch rate $rate")
  }

  @Test
  fun floorKeepsSwitchesPossible() {
    val ratings = Ratings(mapOf("m" to 1.0), floor = 0.01)
    val s = ratings.switchWeight(ratings.rating("m"))
    assertEquals(0.01, s, 1e-12)
    assertTrue(switchRate(s, 50_000) > 0.0)
  }

  @Test
  fun unlistedMethodsAreUnaffected() {
    val ratings = Ratings(mapOf("m" to 0.95), floor = 0.01)
    assertEquals(1.0, ratings.rating("other"))
    assertEquals(1.0, ratings.switchWeight(ratings.rating("other")))
    assertFalse((1..1000).any { Ratings.keeps(it / 1001.0, 1.0) })
    assertEquals(3.0, Ratings.stickiness(3.0, 1.0))
  }

  @Test
  fun aTrailingCommentAndAByteOrderMarkAreAccepted() {
    val ratings =
        Ratings.parse("\uFEFFcom.example.A.log    0.9   # why\ncom.example.B.log 0.5\n", 0.01)
    assertEquals(mapOf("com.example.A.log" to 0.9, "com.example.B.log" to 0.5), ratings.confidence)
  }

  @Test
  fun aMethodListedTwiceIsRejected() {
    val e =
        kotlin.test.assertFailsWith<IllegalArgumentException> {
          Ratings.parse("com.example.A.log 0.9\ncom.example.A.log 0.5\n", 0.01)
        }
    assertTrue("line 2" in e.message!! && "com.example.A.log" in e.message!!, e.message)
  }
}
