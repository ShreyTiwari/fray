package org.pastalab.fray.core.ga.island

import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.config.GaConfigLoader
import org.pastalab.fray.core.ga.config.Role
import org.pastalab.fray.core.ga.engine.RunRecord
import org.pastalab.fray.core.ga.eval.Campaign
import org.pastalab.fray.core.ga.eval.Coverage
import org.pastalab.fray.core.ga.eval.Extracted
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.trace.Observation
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.ThreadId

class SyncTest {
  private val dir = Files.createTempDirectory("campaign")

  private fun campaign() =
      Campaign(
          mapOf(
              "v" to
                  Coverage(
                      EvaluatorConfig(
                          "v",
                          "coverage",
                          kind = "state",
                          key = "v",
                          role = Role.OBJECTIVE,
                      )
                  )
          )
      )

  private fun trace(vararg values: Long) =
      RunTrace(
          emptyList(),
          emptyList(),
          values.map { Observation(0, ThreadId("r", "r"), "v", it) },
          emptyList(),
          null,
          Outcome.Pass,
      )

  /** Islands 0 to 2 decode alike; island 3 does not. */
  private val groups = listOf("keys", "keys", "keys", "pos")

  private fun sync(i: Int) = Sync(dir, i, groups)

  @Test
  fun countsBecomeCampaignWide() {
    val one = campaign()
    val two = campaign()
    one.add(trace(5))
    two.add(trace(6))
    sync(0).shareCounts(one)
    sync(1).shareCounts(two)
    val feature = Coverage.stateFeature("v", 5)
    assertEquals(1, two.view("v").runsWith(feature))
    assertEquals(2, two.features("v"))
    // A feature another island found is not new here.
    assertTrue(two.add(trace(5)).newFeatures.isEmpty())
    assertEquals(2, two.view("v").runsWith(feature))
    // Completeness counts the campaign's features too: feature 5 is in two runs, 6 in one.
    assertEquals(2.5, two.chao2("v"))
  }

  @Test
  fun aFinishedIslandOwnsNothing() {
    val s = sync(0)
    sync(2).writeOwn("state.json", "{}")
    s.refresh()
    for (hash in -500..500) assertTrue(s.ownerOf(hash) in setOf(0, 1), "niche $hash")
  }

  @Test
  fun quantileNichesDoNotDecideOwnership() {
    val by = listOf("outcome", "counter.v:quantiles(4)")
    assertEquals(
        Sync.ownership(listOf("Pass", 1), by),
        Sync.ownership(listOf("Pass", 3), by),
    )
    assertTrue(
        Sync.ownership(listOf("Pass", 1L), listOf("outcome", "minhash(hb)")) !=
            Sync.ownership(listOf("Pass", 2L), listOf("outcome", "minhash(hb)"))
    )
  }

  @Test
  fun anUnreadableMigrantLosesNoOther() {
    val genome = Genome(sources = listOf(DrawSource(Scope.All, 9)))
    val from = sync(0)
    from.send(Migrant(genome, RunRecord(), emptyMap()), 1)
    Files.writeString(from.dir(1).resolve("inbox").resolve("0-0000.json"), "not json")
    from.send(Migrant(genome, RunRecord(), emptyMap()), 1)
    assertEquals(2, sync(1).take().size)
    assertTrue(sync(1).take().isEmpty())
  }

  @Test
  fun eachNicheHasOneOwnerInItsGroup() {
    for (hash in -500..500) {
      assertEquals(1, (0..2).count { sync(it).owns(hash) }, "niche $hash")
    }
  }

  @Test
  fun aloneInAGroupOwnsEverything() {
    assertTrue((-500..500).all { sync(3).owns(it) })
  }

  @Test
  fun migrantsArriveOnce() {
    val genome = Genome(params = mapOf("g" to 0.5), sources = listOf(DrawSource(Scope.All, 9)))
    val migrant =
        Migrant(
            genome,
            RunRecord(values = mapOf("v.x" to 1.0)),
            mapOf("v" to Extracted(mapOf(3L to 1))),
        )
    val from = sync(0)
    val to = sync(1)
    from.send(migrant, 1)
    val arrived = to.take()
    assertEquals(listOf(genome), arrived.map { it.genome })
    assertEquals(migrant.extracts, arrived.single().extracts)
    assertEquals(migrant.record.values, arrived.single().record.values)
    assertEquals(emptyList<Migrant>(), to.take())
    assertEquals(1, from.sent)
    assertEquals(1, to.taken)
  }

  @Test
  fun migrantsStayInTheirGroup() {
    val config = Files.createTempFile("ga", ".json")
    config.writeText(
        """{"task": {"program": {"classpath": "cp", "main": "Main"}, "resources": {"wall_clock": "1m", "cores": 4}},
            "scheduler": {"islands": [{"count": 3}, {"count": 1, "interpreter": {"name": "pos"}}]}}"""
    )
    val keys = GaConfigLoader.islands(config).map { Sync.groupOf(it) }
    assertEquals(2, keys.toSet().size)
    for (i in 0..3) {
      val s = Sync(dir, i, keys)
      val owners = (-500..500).map { s.ownerOf(it) }.toSet()
      assertEquals(if (i < 3) setOf(0, 1, 2) else setOf(3), owners)
    }
  }
}
