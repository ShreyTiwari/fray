package org.pastalab.fray.core.ga.engine

import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.pastalab.fray.core.concurrency.operations.MemoryOperation
import org.pastalab.fray.core.concurrency.operations.Operation
import org.pastalab.fray.core.ga.GaSession
import org.pastalab.fray.core.ga.config.GaConfigLoader
import org.pastalab.fray.core.ga.config.RatingsUse
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.trace.Decision
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Observation
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.Resource
import org.pastalab.fray.core.ga.trace.ResourceKind
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.Site
import org.pastalab.fray.core.ga.trace.ThreadId
import org.pastalab.fray.runtime.MemoryOpType

/** The engine without Fray: a stub interpreter, and runs made up from the genome. */
class EngineModelTest {
  private var value = 0L

  private fun engine(
      operators: String,
      interpreter: Class<*> = StubInterpreter::class.java,
      evaluators: String = "",
  ): Engine {
    val dir = Files.createTempDirectory("model")
    val config = dir.resolve("ga.json")
    config.writeText(
        """{"task": {"program": {"classpath": "cp", "main": "Main"}, "resources": {"wall_clock": "1m", "cores": 1}},
            "evaluators": [{"name": "x", "use": "coverage", "kind": "state", "key": "x", "role": "objective"}$evaluators],
            "scheduler": {"seed": 7, "interpreter": {"class": "${interpreter.name}"},
                          "population": {"size": 100, "generation": 20}, "operators": {$operators}}}"""
    )
    return GaSession(GaConfigLoader.load(config), dir, withEngine = true).engine!!
  }

  /** A trace whose number of never-seen values, so its rarity, grows with gene `g`. */
  private fun trace(
      genome: Genome,
      outcome: Outcome = Outcome.Pass,
      result: Any? = null,
  ): RunTrace {
    val g = genome.params["g"] ?: 0.5
    val n = 1 + floor(20 * g).toInt()
    val thread = ThreadId("r", "main")
    return RunTrace(
        emptyList(),
        emptyList(),
        (0 until n).map { Observation(0, thread, "x", value++) },
        emptyList(),
        result,
        outcome,
    )
  }

  private fun run(engine: Engine, outcome: (Planned) -> Outcome = { Outcome.Pass }) {
    val planned = engine.plan()
    engine.finish(planned, trace(planned.genome, outcome(planned)), 1_000_000)
  }

  private fun topMean(engine: Engine) =
      engine.population
          .best(engine.population.members.size / 5)
          .map { it.genome.params.getValue("g") }
          .average()

  @Test
  fun selectionMovesAnEasyGene() {
    val engine = engine("\"immigrant\": {\"share\": 0, \"from\": []}")
    repeat(20) { run(engine) }
    val first = topMean(engine)
    repeat(29 * 20) { run(engine) }
    val last = topMean(engine)
    println("gene g, top fifth: generation 1 %.3f, generation 30 %.3f".format(first, last))
    assertTrue(last > first, "generation 1 $first, generation 30 $last")
  }

  @Test
  fun immigrantWithoutImportCountsButDoesNotJoin() {
    val engine = engine("\"immigrant\": {\"share\": 0.9, \"from\": [\"pos\"]}")
    val immigrants = ArrayList<Long>()
    repeat(100) {
      val planned = engine.plan()
      val trace = trace(planned.genome)
      val before = engine.campaign.features("x")
      engine.finish(planned, trace, 1_000_000)
      if (planned.interpreter.name == "pos") {
        immigrants.add(planned.runId)
        assertEquals(before + trace.observations.size, engine.campaign.features("x"))
      }
    }
    assertTrue(immigrants.isNotEmpty())
    val members = engine.population.members.map { it.runId }.toSet()
    assertTrue(immigrants.none { it in members })
  }

  @Test
  fun unmetNeedsDisableAnOperator() {
    val engine = engine("\"immigrant\": {\"share\": 0.2, \"from\": []}")
    assertEquals(emptySet(), engine.enabledOperators())
    repeat(30) { run(engine) }
    assertEquals(setOf("reseed", "crossover"), engine.enabledOperators())
  }

  @Test
  fun deadlocksAndTimeoutsEnterTheHallOfFame() {
    val engine = engine("\"immigrant\": {\"from\": []}")
    val outcomes = ArrayDeque(listOf(Outcome.Deadlock, Outcome.Timeout, Outcome.Bug("x")))
    repeat(3) { run(engine) { outcomes.removeFirst() } }
    assertEquals(setOf("Deadlock", "Timeout", "x"), engine.hallOfFame.entries.keys)
  }

  @Test
  fun generationOneImmigrantsAreNotCredited() {
    val engine = engine("\"immigrant\": {\"share\": 0.01, \"from\": [\"pos\"]}")
    repeat(20) { run(engine) }
    val p = engine.operatorProbabilities().getValue("immigrant")
    assertTrue(p < 0.1, "immigrant at $p after generation 1")
  }

  @Test
  fun anImmigrantsBugIsKeptAsItsImport() {
    val engine =
        engine("\"immigrant\": {\"share\": 0.9, \"from\": [\"pos\"]}", ImportingStub::class.java)
    repeat(40) {
      run(engine) { if (it.interpreter.name == "pos") Outcome.Bug("x") else Outcome.Pass }
    }
    val entry = engine.hallOfFame.entries.getValue("x")
    assertEquals(ImportingStub::class.java.name, entry.interpreter.className)
    assertTrue(DrawSource(Scope.All, 99) in entry.genome.sources, entry.genome.toString())
  }

  @Test
  fun engineErrorsDoNotReachFray() {
    val engine =
        engine(
            "\"immigrant\": {\"from\": []}",
            ThrowingOperatorStub::class.java,
            """, {"name": "bad", "class": "${ThrowingEvaluator::class.java.name}", "role": "measure"}""",
        )
    repeat(80) {
      engine.nextRun()
      engine.runDone(trace(engine.current!!.genome))
    }
    assertTrue(engine.engineErrors > 0)
  }

  @Test
  fun anOperatorWithShareZeroIsOff() {
    val engine = engine("\"reseed\": 0, \"immigrant\": {\"from\": []}")
    repeat(30) { run(engine) }
    assertEquals(setOf("crossover"), engine.enabledOperators())
  }

  @Test
  fun theDeterminismCheckDecodesOneGenomeTwice() {
    val engine = engine("\"immigrant\": {\"from\": []}", GrowingStub::class.java)
    val plans =
        (0 until 4).map { i ->
          engine.plan().also { if (i == 2) (engine.interpreter as GrowingStub).grow() }
        }
    assertEquals(plans[2].genome, plans[3].genome)
  }

  @Test
  fun diagnosticsCountNichesNewSinceTheLastLine() {
    val engine = engine("\"immigrant\": {\"from\": []}")
    repeat(20) { run(engine) }
    val line = buildJsonObject { engine.diagnostics(this) }
    assertTrue(
        line.getValue("niches").jsonObject.getValue("new").jsonPrimitive.int > 0,
        line.toString(),
    )
  }

  @Test
  fun membersKeepTheirResultAsText() {
    val engine = engine("\"immigrant\": {\"from\": []}")
    repeat(5) {
      val planned = engine.plan()
      engine.finish(planned, trace(planned.genome, result = StringBuilder("history")), 1_000_000)
    }
    assertTrue(engine.population.members.all { it.run.result == "history" })
  }

  @Test
  fun aMissedConstraintReachesTheRunRecord() {
    val engine =
        engine(
            "",
            evaluators =
                """, {"name": "c", "use": "constraints", "role": "objective", "constraints":
                    {"c1": {"before": {"thread": "r.0"}, "after": {"thread": "r.1"}}}}""",
        )
    val r0 = ThreadId("r.0", "r.0")
    val r1 = ThreadId("r.1", "r.1")
    val x = Resource(ResourceKind.FIELD, "C#x")
    fun write(t: ThreadId) = EventId(t, Site("C.run"), Op.WRITE, x, 0)
    // r.1 writes first, chosen at decision 0 while r.0's write was pending: c1 is missed there.
    val operations = java.util.IdentityHashMap<Event, Operation?>()
    fun event(step: Int, t: ThreadId) =
        Event(step, write(t)).also {
          operations[it] = MemoryOperation(1, MemoryOpType.MEMORY_WRITE)
        }
    val first = event(0, r1)
    val decision = Decision(0, mapOf(r0 to event(0, r0), r1 to first), r1, false)
    val trace =
        RunTrace(
            listOf(decision),
            listOf(first, event(1, r0)),
            emptyList(),
            emptyList(),
            null,
            Outcome.Pass,
            operations,
        )
    val planned = engine.plan()
    engine.finish(planned, trace, 1_000_000)
    assertEquals(
        listOf<Int?>(0),
        engine.population.members.single().run.missed.map { it.decidedAt },
    )
  }

  @Test
  fun aReplayGenomeMustCoverEveryKey() {
    val dir = Files.createTempDirectory("model")
    val genome = dir.resolve("g.json")
    genome.writeText(Genome(sources = listOf(DrawSource(Scope.Positions(0, 10), 1))).toJson())
    val config = dir.resolve("ga.json")
    config.writeText(
        """{"task": {"program": {"classpath": "cp", "main": "Main"}, "resources": {"wall_clock": "1m", "cores": 1}},
            "scheduler": {"interpreter": {"class": "${StubInterpreter::class.java.name}"}, "replay": "$genome"}}"""
    )
    val e =
        assertFailsWith<IllegalArgumentException> {
          GaSession(GaConfigLoader.load(config), dir, withEngine = true)
        }
    assertTrue("scheduler.replay" in e.message!!, e.message)
  }

  @Test
  fun theFoundShareCountsOnlyEventsInTheProgram() {
    val thread = ThreadId("r", "main")
    val program = EventId(thread, Site("com.example.Main.run"), Op.WRITE, null, 0)
    val jdk =
        EventId(thread, Site("java.util.concurrent.ConcurrentHashMap.setTabAt"), Op.WRITE, null, 0)
    val dir = Files.createTempDirectory("model")
    val genome = dir.resolve("g.json")
    val pins = setOf<DrawKey>(DrawKey.Event(program), DrawKey.Event(jdk))
    genome.writeText(
        Genome(
                sources = listOf(DrawSource(Scope.All, 1)),
                draws = pins.associateWith { 0.5 },
                pinned = pins,
            )
            .toJson()
    )
    val config = dir.resolve("ga.json")
    config.writeText(
        """{"task": {"program": {"classpath": "cp", "main": "Main"}, "resources": {"wall_clock": "1m", "cores": 1}},
            "scheduler": {"interpreter": {"class": "${StubInterpreter::class.java.name}"}, "replay": "$genome"}}"""
    )
    val engine = GaSession(GaConfigLoader.load(config), dir, withEngine = true).engine!!
    engine.nextRun()
    engine.runDone(
        RunTrace(
            emptyList(),
            listOf(Event(0, program)),
            emptyList(),
            emptyList(),
            null,
            Outcome.Pass,
        )
    )
    assertEquals(1.0, engine.importFound)
  }

  private fun ratingsConfig(dir: java.nio.file.Path, scheduler: String): java.nio.file.Path {
    val file = dir.resolve("r.conf")
    file.writeText("com.example.Main.log 0.95\n")
    val config = dir.resolve("ga.json")
    config.writeText(
        """{"task": {"program": {"classpath": "cp", "main": "Main"}, "resources": {"wall_clock": "1m", "cores": 1}},
            "scheduler": {"interpreter": {"class": "${StubInterpreter::class.java.name}"},
                          "ratings": {"file": "$file", "use": "gate"}$scheduler}}"""
    )
    return config
  }

  @Test
  fun aReplayedEntryKeepsItsRatings() {
    val dir = Files.createTempDirectory("model")
    val entry = dir.resolve("entry.json")
    entry.writeText(
        """{"signature": "x", "run": 3, "wall_s": 1.0,
            "interpreter": {"class": "${StubInterpreter::class.java.name}", "settings": {"max_step": 5}},
            "genome": {"sources": [{"scope": {"type": "all"}, "seed": 1}]}}"""
    )
    val engine =
        GaSession(
                GaConfigLoader.load(ratingsConfig(dir, """, "replay": "$entry"""")),
                dir,
                withEngine = true,
            )
            .engine!!
    assertEquals(RatingsUse.GATE, engine.ratingUse(engine.plan()))
  }

  @Test
  fun ratingsByAnInterpreterThatIgnoresThemAreRejected() {
    val dir = Files.createTempDirectory("model")
    val config = ratingsConfig(dir, "")
    config.writeText(config.readText().replace("\"use\": \"gate\"", "\"use\": \"interpreter\""))
    val e =
        assertFailsWith<IllegalArgumentException> {
          GaSession(GaConfigLoader.load(config), dir, withEngine = true)
        }
    assertTrue("scheduler.ratings.use" in e.message!!, e.message)
  }
}
