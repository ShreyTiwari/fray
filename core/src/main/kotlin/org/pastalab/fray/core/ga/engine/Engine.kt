package org.pastalab.fray.core.ga.engine

import java.nio.file.Path
import java.util.SplittableRandom
import kotlin.io.path.readText
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.pastalab.fray.core.ga.DecisionLog
import org.pastalab.fray.core.ga.GeneticScheduler
import org.pastalab.fray.core.ga.RunDecoder
import org.pastalab.fray.core.ga.config.GaConfig
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Draws
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.interp.Interpreter
import org.pastalab.fray.core.ga.interp.ParamSpec
import org.pastalab.fray.core.ga.interp.effectiveParams
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.TraceRecorder
import org.pastalab.fray.core.logger.FrayLogger

/**
 * What happens between runs. For now each run decodes a fresh random genome, or the genome in
 * `scheduler.replay`; after the warm-up runs, one genome is decoded twice to check determinism.
 */
class Engine(
    private val config: GaConfig,
    val interpreter: Interpreter,
    internal val recorder: TraceRecorder,
    private val logger: FrayLogger?,
) {
  private val overrides = config.scheduler.interpreter.params
  private var declared = -1
  private var cached = emptyMap<String, ParamSpec>()

  /** The interpreter's parameter genes with overrides; `keys` adds genes as it meets threads. */
  val params: Map<String, ParamSpec>
    get() {
      val specs = interpreter.params
      if (specs.size != declared) {
        cached = effectiveParams(specs, overrides)
        declared = specs.size
      }
      return cached
    }

  internal val epsilon = config.scheduler.epsilon
  private val warmup = config.scheduler.determinism.warmupRuns
  private val replay = config.scheduler.replay?.let { Genome.fromJson(Path.of(it).readText()) }
  private var checked: List<DecisionLog>? = null

  var runs = 0
    private set

  var interpreterErrors = 0
    private set

  /** `pending`, `passed` or `failed`; `off` when replaying a genome. */
  var determinism = if (replay != null) "off" else "pending"
    private set

  /** For a genome with pinned draws, the share of its pinned events the last run met. */
  var importFound: Double? = null
    private set

  /** The last run that finished. */
  var lastRun: RunDecoder? = null
    private set

  /** The run being decoded: after the last run, Fray prepares one more that never runs. */
  var current: RunDecoder? = null
    private set

  fun nextRun(): GeneticScheduler {
    val index = runs++
    val genome = replay ?: randomGenome(if (index == warmup + 1) warmup else index)
    val run = RunDecoder(this, genome, index)
    current = run
    try {
      interpreter.begin(run.reader)
    } catch (e: Throwable) {
      interpreterError(e, run)
    }
    return GeneticScheduler(run.runtimeRandom, run)
  }

  /**
   * A genome with random parameter genes and one seed, a function of the config's seed and [index].
   */
  fun randomGenome(index: Int): Genome {
    val rng = SplittableRandom(Draws.mix(config.scheduler.seed, index.toLong()))
    return Genome(
        params =
            params.mapValues { (_, p) ->
              p.range.start + rng.nextDouble() * (p.range.endInclusive - p.range.start)
            },
        sources = listOf(DrawSource(Scope.All, rng.nextLong())),
    )
  }

  fun runDone(trace: RunTrace) {
    val run = current ?: return
    lastRun = run
    val pinned = run.genome.pinned.mapNotNullTo(HashSet()) { (it as? DrawKey.Event)?.id }
    if (pinned.isNotEmpty()) {
      val seen = trace.events.mapTo(HashSet()) { it.id }
      importFound = pinned.count { it in seen }.toDouble() / pinned.size
    }
    if (determinism != "pending") return
    if (run.index == warmup) {
      checked = run.decisions
    } else if (run.index == warmup + 1) {
      determinism = if (run.decisions == checked) "passed" else "failed"
      if (determinism == "failed") {
        logger?.info(
            "GA determinism check failed: runs $warmup and ${warmup + 1} decoded the same genome " +
                "and made different decisions"
        )
      }
    }
  }

  internal fun interpreterError(e: Throwable, run: RunDecoder) {
    if (interpreterErrors++ == 0) {
      logger?.info("GA interpreter ${interpreter.name} threw in run ${run.index}: $e")
    }
  }

  fun diagnostics(o: JsonObjectBuilder) {
    o.putJsonObject("engine") {
      put("interpreter", interpreter.name)
      put("interpreter_errors", interpreterErrors)
      put("determinism", determinism)
      importFound?.let { put("import_found", it) }
    }
  }
}
