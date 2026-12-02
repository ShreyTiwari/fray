package org.pastalab.fray.core.ga.engine

import java.nio.file.Files
import kotlin.io.path.writeText
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.pastalab.fray.core.ga.GaSession
import org.pastalab.fray.core.ga.config.GaConfigLoader
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.trace.Observation
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.ThreadId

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
  private fun trace(genome: Genome, outcome: Outcome = Outcome.Pass): RunTrace {
    val g = genome.params["g"] ?: 0.5
    val n = 1 + floor(20 * g).toInt()
    val thread = ThreadId("r", "main")
    return RunTrace(
        emptyList(),
        emptyList(),
        (0 until n).map { Observation(0, thread, "x", value++) },
        emptyList(),
        null,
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
    repeat(100) { run(engine) }
    val immigrants = engine.history.filter { it.operator == "immigrant" }
    assertTrue(immigrants.isNotEmpty())
    assertEquals(100L, engine.campaign.runs)
    val members = engine.population.members.map { it.runId }.toSet()
    assertTrue(immigrants.none { it.runId in members })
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
}
