package org.pastalab.fray.core.ga.config

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GaConfigLoaderTest {
  private val task =
      """{"program": {"classpath": "cp", "main": "Main"}, "resources": {"wall_clock": "1m", "cores": 4}}"""

  private fun load(json: String): GaConfig {
    val file = Files.createTempFile("ga", ".json")
    file.writeText(json)
    return GaConfigLoader.load(file)
  }

  @Test
  fun taskOnlyConfigGetsDesignDefaults() {
    val c = load("""{"task": $task}""")
    val s = c.scheduler
    assertEquals("keys", s.interpreter.name)
    assertEquals(500, s.population.size)
    assertEquals(100, s.population.generation)
    assertEquals(listOf("outcome", "minhash(hb)"), s.niches.by)
    assertEquals(125, s.niches.max)
    with(s.operators) {
      listOf(reseed.share, reset.share, crossover.share, swap.share, immigrant.share).forEach {
        assertEquals(0.2, it)
      }
      assertEquals(0.05, floor)
    }
    assertEquals(200, s.migrateEveryRuns)
    val objectives = c.evaluators.filter { it.role == Role.OBJECTIVE }
    assertEquals(
        listOf(Triple("coverage", "hb_edge", null), Triple("coverage", "state", "result")),
        objectives.map { Triple(it.use, it.kind, it.key) },
    )
    assertEquals(
        listOf("hb_class"),
        c.evaluators.filter { it.role == Role.MEASURE }.map { it.kind },
    )
    assertEquals(0.01, s.ratings.floor)
    assertEquals(RatingsUse.AUTO, s.ratings.use)
    with(c.agent.triggers) {
      assertEquals(listOf(20, 10, 20), listOf(plateauGenerations, minGapGenerations, maxCalls))
    }
    assertEquals(ThreadIdentity.SPAWN_PATH, s.identity.thread)
    assertEquals(0.001, s.epsilon)
  }

  @Test
  fun designExampleParses() {
    val c = GaConfigLoader.load(Path.of(javaClass.getResource("design-example.json")!!.toURI()))
    assertEquals(listOf("--no-ignore-timed-block"), c.task.program.fray)
    assertEquals(16, c.task.resources.cores)
    assertEquals("counter", c.feedback.capture[0].key)
    assertEquals("com.example.QueueStates", c.evaluators[3].className)
    assertEquals(7, c.scheduler.seed)
    assertEquals(0.25, c.scheduler.operators.reseed.share)
    assertEquals(0.25, c.scheduler.operators.reset.share)
    assertEquals(0.15, c.scheduler.operators.swap.share)
    assertEquals(listOf("random", "pos", "pct3", "surw"), c.scheduler.operators.immigrant.from)
    assertEquals(listOf("failing.trace"), c.scheduler.seeding.imports)
    assertEquals("Evictor-*", c.scheduler.shapeGroups[0].threads.name)
    assertEquals("pct", c.scheduler.islands[1].interpreter?.name)
    assertEquals(listOf("hb"), c.scheduler.islands[1].objectives)
    assertEquals(listOf("values.new == 0 for 20 generations"), c.agent.wakeIf)
  }

  @Test
  fun unknownKeyIsRejectedWithItsPath() {
    val e =
        assertFailsWith<IllegalArgumentException> {
          load("""{"task": $task, "scheduler": {"popluation": {}}}""")
        }
    assertTrue(e.message!!.contains("scheduler.popluation"), e.message)
  }

  @Test
  fun engineOwnedFrayOptionIsRejected() {
    for (option in listOf("--scheduler", "--memory")) {
      val withOption = task.replace(""""main": "Main"""", """"main": "Main", "fray": ["$option"]""")
      val e = assertFailsWith<IllegalArgumentException> { load("""{"task": $withOption}""") }
      assertTrue(e.message!!.contains(option), e.message)
    }
  }

  private fun rejected(json: String): String =
      assertFailsWith<IllegalArgumentException> { load("""{"task": $task, $json}""") }.message!!

  @Test
  fun unknownBaselineIsRejected() {
    val m = rejected(""""scheduler": {"operators": {"immigrant": {"from": ["pos", "fifo"]}}}""")
    assertTrue("scheduler.operators.immigrant.from" in m && "fifo" in m, m)
  }

  @Test
  fun unknownNicheDescriptorIsRejected() {
    val bucket = rejected(""""scheduler": {"niches": {"by": ["hb.max:cubes"]}}""")
    assertTrue("scheduler.niches.by" in bucket && "cubes" in bucket, bucket)
    val minhash = rejected(""""scheduler": {"niches": {"by": ["minhash(nope)"]}}""")
    assertTrue("scheduler.niches.by" in minhash && "nope" in minhash, minhash)
  }

  @Test
  fun aPopulationTooSmallForANicheIsRejected() {
    val m = rejected(""""scheduler": {"population": {"size": 2, "generation": 2}}""")
    assertTrue("scheduler.niches.max" in m, m)
  }

  @Test
  fun aRatingsFloorOutsideZeroToOneIsRejected() {
    for (floor in listOf("0", "-0.1", "1.5")) {
      val m = rejected(""""scheduler": {"ratings": {"floor": $floor}}""")
      assertTrue("scheduler.ratings.floor" in m, m)
    }
  }

  @Test
  fun directedSettingsOutOfRangeAreRejected() {
    fun evaluator(extra: String) =
        """"evaluators": [{"name": "c", "use": "constraints", "role": "objective", $extra
          "constraints": {"c1": {"before": {"op": "READ"}, "after": {"op": "WRITE"}}}}]"""
    for ((config, key) in
        listOf(
            evaluator(""""window": 0,""") to "evaluators.c.window",
            evaluator(""""weight_floor": 0,""") to "evaluators.c.weight_floor",
            """"scheduler": {"failure_constraints": {"last_events": 0}}""" to
                "scheduler.failure_constraints.last_events",
            """"scheduler": {"failure_constraints": {"max": 0}}""" to
                "scheduler.failure_constraints.max",
            """"scheduler": {"operators": {"reset": {"frontier_window": -1}}}""" to
                "scheduler.operators.reset.frontier_window",
        )) {
      val m = rejected(config)
      assertTrue(key in m, m)
    }
  }

  @Test
  fun anUnknownEvaluatorBucketIsRejected() {
    val m =
        rejected(
            """"evaluators": [{"name": "c", "use": "coverage", "kind": "state", "key": "c", "role": "objective", "bucket": "cubes"}]"""
        )
    assertTrue("evaluators.c.bucket" in m && "cubes" in m, m)
    val fraction =
        rejected(
            """"evaluators": [{"name": "c", "use": "coverage", "kind": "state", "key": "c", "role": "objective", "bucket": "width(0.5)"}]"""
        )
    assertTrue("width(0.5)" in fraction, fraction)
  }
}
