package org.pastalab.fray.core.ga.config

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonTransformingSerializer
import kotlinx.serialization.json.buildJsonObject
import org.pastalab.fray.core.ga.trace.Op

@Serializable
data class GaConfig(
    val task: Task,
    val feedback: Feedback = Feedback(),
    val evaluators: List<EvaluatorConfig> = DEFAULT_EVALUATORS,
    val change: Change = Change(),
    val scheduler: SchedulerConfig = SchedulerConfig(),
    val diagnostics: DiagnosticsConfig = DiagnosticsConfig(),
    val agent: AgentConfig = AgentConfig(),
    val plugins: List<String> = emptyList(),
)

@Serializable
data class Task(
    val program: Program,
    val goal: String = "",
    val inputs: Inputs = Inputs(),
    val resources: Resources,
)

@Serializable
data class Program(
    val classpath: String,
    val main: String,
    val args: List<String> = emptyList(),
    val jvm: List<String> = emptyList(),
    val fray: List<String> = emptyList(),
)

@Serializable
data class Inputs(
    val diff: String? = null,
    val recordings: List<String> = emptyList(),
    val ratings: String? = null,
)

@Serializable
data class Resources(
    @SerialName("wall_clock") val wallClock: String,
    val cores: Int,
    val runs: Int? = null,
)

@Serializable data class Feedback(val capture: List<Capture> = emptyList())

@Serializable data class Capture(val field: String, val key: String? = null)

@Serializable
data class EvaluatorConfig(
    val name: String,
    val use: String? = null,
    @SerialName("class") val className: String? = null,
    val kind: String? = null,
    val key: String? = null,
    val role: Role,
    val score: String = "rarity",
    val scope: ScopeConfig = ScopeConfig(),
    @SerialName("writes_to_reads") val writesToReads: Boolean = false,
    val occurrence: Boolean = false,
    val bucket: String = "exact",
    /** Runs over which status and value means are taken (§4.3's W). */
    val window: Int = 200,
    /** `constraints`: ordering constraints by name. */
    val constraints: Map<String, ConstraintConfig> = emptyMap(),
    /** `constraints`: the least weight a constraint keeps, however often runs satisfy it. */
    @SerialName("weight_floor") val weightFloor: Double = 0.01,
    /** `waypoints`: the waypoint names to reach, in order. */
    val waypoints: List<String> = emptyList(),
    /** `state_target`: the value to reach for observations under `key`, and the distance scale. */
    val target: Double? = null,
    val scale: Double? = null,
)

/** The [before] event runs before the [after] event. */
@Serializable data class ConstraintConfig(val before: EventPattern, val after: EventPattern)

/** An event by identity (§4.2): what is left out matches anything. */
@Serializable
data class EventPattern(
    val thread: String? = null,
    val site: String? = null,
    val op: Op? = null,
    val resource: String? = null,
    val k: Int? = null,
)

@Serializable
data class ScopeConfig(
    val threads: List<String> = emptyList(),
    val sites: List<String> = emptyList(),
    val resources: List<String> = emptyList(),
    /** Only code the diff in `change.diff` (or `task.inputs.diff`) changes. */
    val changed: Boolean = false,
)

@Serializable
enum class Role {
  @SerialName("objective") OBJECTIVE,
  @SerialName("measure") MEASURE,
}

val DEFAULT_EVALUATORS =
    listOf(
        EvaluatorConfig("hb", use = "coverage", kind = "hb_edge", role = Role.OBJECTIVE),
        EvaluatorConfig(
            "result",
            use = "coverage",
            kind = "state",
            key = "result",
            role = Role.OBJECTIVE,
        ),
        EvaluatorConfig("hbclass", use = "coverage", kind = "hb_class", role = Role.MEASURE),
    )

@Serializable data class Change(val diff: String? = null)

@Serializable
data class SchedulerConfig(
    val seed: Long = 0,
    val interpreter: InterpreterConfig = InterpreterConfig("keys"),
    val population: PopulationConfig = PopulationConfig(),
    val niches: NichesConfig = NichesConfig(),
    val operators: OperatorsConfig = OperatorsConfig(),
    val seeding: SeedingConfig = SeedingConfig(),
    @SerialName("shape_groups") val shapeGroups: List<ShapeGroup> = emptyList(),
    val ratings: RatingsConfig = RatingsConfig(),
    val focus: FocusConfig = FocusConfig(),
    val identity: IdentityConfig = IdentityConfig(),
    /** One island per core when left out (§5). */
    /** Optional: independent campaigns run side by side and merged at the end (§1.6). */
    val parallel: List<ParallelConfig>? = null,
    val epsilon: Double = 0.001,
    val replay: String? = null,
    val determinism: DeterminismConfig = DeterminismConfig(),
    @SerialName("failure_constraints")
    val failureConstraints: FailureConstraintsConfig = FailureConstraintsConfig(),
)

/**
 * D14: a saved bug's constraints come from the resources its failing thread touched in its last
 * [lastEvents] events, at most [max] of them.
 */
@Serializable
data class FailureConstraintsConfig(
    @SerialName("last_events") val lastEvents: Int = 10,
    val max: Int = 50,
)

/**
 * The determinism check (§1.7) decodes one genome twice, after [warmupRuns] other runs: the JVM's
 * first run initializes classes, and SURW builds its cross-run state over two runs.
 */
@Serializable data class DeterminismConfig(@SerialName("warmup_runs") val warmupRuns: Int = 2)

@Serializable
data class InterpreterConfig(
    val name: String? = null,
    @SerialName("class") val className: String? = null,
    val settings: JsonObject = JsonObject(emptyMap()),
    val params: Map<String, ParamOverride> = emptyMap(),
)

/** Changes a parameter gene's range or default from what the interpreter declares. */
@Serializable
data class ParamOverride(
    val min: Double? = null,
    val max: Double? = null,
    val default: Double? = null,
)

@Serializable data class PopulationConfig(val size: Int = 500, val generation: Int = 100)

@Serializable data class NichesConfig(val by: List<String>? = null, val max: Int? = null)

@Serializable
data class OperatorsConfig(
    @Serializable(with = ReseedShorthand::class) val reseed: ReseedConfig = ReseedConfig(),
    @Serializable(with = ResetShorthand::class) val reset: ResetConfig = ResetConfig(),
    @Serializable(with = ShareShorthand::class) val crossover: ShareConfig = ShareConfig(),
    @Serializable(with = SwapShorthand::class) val swap: SwapConfig = SwapConfig(),
    @Serializable(with = ImmigrantShorthand::class)
    val immigrant: ImmigrantConfig = ImmigrantConfig(),
    val floor: Double = 0.05,
    val pursuit: PursuitConfig = PursuitConfig(),
    @Serializable(with = EdaShorthand::class) val eda: EdaConfig = EdaConfig(),
)

/**
 * Extension E2, off unless given a share: genes sampled from Gaussians refit each generation to the
 * [topFraction] best individuals without pinned draws.
 */
@Serializable
data class EdaConfig(
    val share: Double = 0.0,
    @SerialName("top_fraction") val topFraction: Double = 0.2,
)

/** Adaptive pursuit's rates: quality follows rewards at [alpha], probabilities move at [beta]. */
@Serializable data class PursuitConfig(val alpha: Double = 0.1, val beta: Double = 0.05)

/**
 * `reset` redraws [count] draws; near a run's `frontier_step`, among the [frontierWindow] decisions
 * from it.
 */
@Serializable
data class ResetConfig(
    val share: Double = 0.2,
    val count: Int = 2,
    @SerialName("frontier_window") val frontierWindow: Int = 10,
)

/**
 * Besides the races where it aims, `swap` keeps at most [racesKept] races per individual to choose
 * from.
 */
@Serializable
data class SwapConfig(
    val share: Double = 0.2,
    @SerialName("races_kept") val racesKept: Int = 100,
)

@Serializable data class ShareConfig(val share: Double = 0.2)

@Serializable data class ReseedConfig(val share: Double = 0.2, val perturb: Double = 0.1)

@Serializable
data class ImmigrantConfig(
    val share: Double = 0.2,
    val from: List<String> = listOf("random", "pos", "pct3", "surw"),
)

/** Accepts `reset: 0.25` as shorthand for `reset: {share: 0.25}`. */
open class Shorthand<T : Any>(serializer: kotlinx.serialization.KSerializer<T>) :
    JsonTransformingSerializer<T>(serializer) {
  override fun transformDeserialize(element: JsonElement): JsonElement =
      if (element is JsonPrimitive) buildJsonObject { put("share", element) } else element
}

object ShareShorthand : Shorthand<ShareConfig>(ShareConfig.serializer())

object ReseedShorthand : Shorthand<ReseedConfig>(ReseedConfig.serializer())

object ResetShorthand : Shorthand<ResetConfig>(ResetConfig.serializer())

object SwapShorthand : Shorthand<SwapConfig>(SwapConfig.serializer())

object EdaShorthand : Shorthand<EdaConfig>(EdaConfig.serializer())

object ImmigrantShorthand : Shorthand<ImmigrantConfig>(ImmigrantConfig.serializer())

@Serializable
data class SeedingConfig(@SerialName("import") val imports: List<String> = emptyList())

@Serializable data class ShapeGroup(val name: String, val threads: ThreadMatch)

@Serializable data class ThreadMatch(val name: String)

@Serializable
data class RatingsConfig(
    val file: String? = null,
    val use: RatingsUse = RatingsUse.AUTO,
    val floor: Double = 0.01,
)

@Serializable
enum class RatingsUse {
  @SerialName("auto") AUTO,
  @SerialName("gate") GATE,
  @SerialName("interpreter") INTERPRETER,
  @SerialName("off") OFF,
}

@Serializable data class FocusConfig(val sites: List<String> = emptyList())

@Serializable data class IdentityConfig(val thread: ThreadIdentity = ThreadIdentity.SPAWN_PATH)

@Serializable
enum class ThreadIdentity {
  @SerialName("spawn_path") SPAWN_PATH,
  @SerialName("role") ROLE,
  @SerialName("none") NONE,
}

/** [count] campaigns, each with these settings over the campaign's. */
@Serializable
data class ParallelConfig(
    val count: Int,
    val interpreter: InterpreterConfig? = null,
    val objectives: List<String>? = null,
    val operators: OperatorsConfig? = null,
    val ratings: RatingsConfig? = null,
)

@Serializable
data class DiagnosticsConfig(
    @SerialName("every_runs") val everyRuns: Int = 100,
    @SerialName("top_fraction") val topFraction: Double = 0.2,
)

@Serializable
data class AgentConfig(
    val triggers: TriggersConfig = TriggersConfig(),
    @SerialName("wake_if") val wakeIf: List<String> = emptyList(),
)

@Serializable
data class TriggersConfig(
    @SerialName("plateau_generations") val plateauGenerations: Int = 20,
    @SerialName("min_gap_generations") val minGapGenerations: Int = 10,
    @SerialName("max_calls") val maxCalls: Int = 20,
)
