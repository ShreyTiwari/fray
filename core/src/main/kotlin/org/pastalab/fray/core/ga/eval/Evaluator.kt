package org.pastalab.fray.core.ga.eval

import java.net.URLClassLoader
import java.nio.file.Path
import kotlinx.serialization.Serializable
import org.pastalab.fray.core.ga.config.GaConfig
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.RunTrace

enum class Need {
  DECISIONS,
  EVENTS,
  SITES,
  OBSERVATIONS,
  RESULT,
}

interface Evaluator {
  val name: String
  val needs: Set<Need>

  fun extract(trace: RunTrace): Extracted

  fun score(run: Extracted, campaign: CampaignView): Map<String, Double>
}

@Serializable
data class Extracted(
    val features: Map<Long, Int> = emptyMap(),
    val firstStep: Map<Long, Int> = emptyMap(),
    val decidedAt: Map<Long, Int> = emptyMap(),
    val values: Map<String, Double> = emptyMap(),
)

interface CampaignView {
  val runs: Int

  fun runsWith(feature: Long): Int

  fun mean(value: String, lastRuns: Int): Double
}

enum class FeatureStatus {
  SATURATED,
  TOO_FINE,
  INFORMATIVE,
  NO_FEATURES,
}

data class RunFeedback(
    val runId: Long,
    val seed: Long,
    val outcome: Outcome,
    val scores: Map<String, Double>,
    val values: Map<String, Double>,
    val newFeatures: List<Attribution>,
    /**
     * Directed parts the run missed, each with the decision that settled it against the run: an
     * evaluator's `decidedAt` for a feature the run does not have.
     */
    val missed: List<Attribution> = emptyList(),
)

@Serializable
data class Attribution(
    val evaluator: String,
    val feature: Long,
    val producedBy: Event,
    val decidedAt: Int?,
)

/** The config's evaluators by name: stock ones from `use`, others from `class` on `plugins`. */
fun buildEvaluators(config: GaConfig): Map<String, Evaluator> {
  val plugins by lazy { pluginLoader(config) }
  val changed by lazy {
    (config.change.diff ?: config.task.inputs.diff)?.let {
      ChangedCode.load(Path.of(it), config.task.program.classpath).also { changed ->
        require(changed.methods.isNotEmpty()) {
          "$it changes no method of a class on task.program.classpath, so scope changed is empty"
        }
      }
    }
  }
  return config.evaluators.associate { e ->
    e.name to
        when {
          e.className != null ->
              plugins.loadClass(e.className).getDeclaredConstructor().newInstance() as Evaluator
          e.use == "coverage" -> Coverage(e, if (e.scope.changed) changed else null)
          e.use == "constraints" -> Constraints(e)
          e.use == "waypoints" -> Waypoints(e)
          e.use == "state_target" -> StateTarget(e)
          else -> throw IllegalArgumentException("evaluators.${e.name}: unknown use '${e.use}'")
        }
  }
}

/** Loads agent-written classes from the config's `plugins` directories and jars (D8). */
fun pluginLoader(config: GaConfig): ClassLoader =
    URLClassLoader(
        config.plugins.map { Path.of(it).toUri().toURL() }.toTypedArray(),
        Evaluator::class.java.classLoader,
    )
