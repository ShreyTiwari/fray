package org.pastalab.fray.core.ga.interp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.pastalab.fray.core.ThreadContext
import org.pastalab.fray.core.ga.config.GaConfig
import org.pastalab.fray.core.ga.config.InterpreterConfig
import org.pastalab.fray.core.ga.config.ParamOverride
import org.pastalab.fray.core.ga.engine.Operator
import org.pastalab.fray.core.ga.eval.Need
import org.pastalab.fray.core.ga.eval.pluginLoader
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.ThreadId

/** Decides what a genome's genes mean: which pending event runs at each decision (§2.1). */
interface Interpreter {
  val name: String
  val params: List<ParamSpec>

  fun configure(settings: ConfigSection?) {}

  fun begin(genome: GenomeView)

  fun choose(decision: DecisionView): ThreadId

  fun importRun(trace: RunTrace): Genome? = null

  /** Operators that only make sense for this interpreter (§2.1), such as `keys`'s `swap`. */
  val operators: List<Operator>
    get() = emptyList()

  val usesRatings: Boolean
    get() = false

  /** What the trace must carry for [choose]; sites cost a stack walk per event. */
  val needs: Set<Need>
    get() = setOf(Need.SITES)
}

interface GenomeView {
  fun param(name: String): Double

  fun draw(key: DrawKey): Double

  fun isPinned(key: DrawKey): Boolean
}

data class ParamSpec(
    val name: String,
    val range: ClosedFloatingPointRange<Double>,
    val default: Double,
)

data class DecisionView(val step: Int, val pending: Map<ThreadId, Event>, val ranLast: ThreadId?) {
  /** Fray's enabled threads, in Fray's order, for the adapters. */
  internal var contexts: Map<ThreadId, ThreadContext> = emptyMap()
  internal var allThreads: Collection<ThreadContext> = emptyList()
}

/** An interpreter's `settings` from the config. */
class ConfigSection(val json: JsonObject) {
  fun int(name: String): Int? = json[name]?.jsonPrimitive?.intOrNull

  fun long(name: String): Long? = json[name]?.jsonPrimitive?.longOrNull

  fun double(name: String): Double? = json[name]?.jsonPrimitive?.doubleOrNull

  fun bool(name: String): Boolean? = json[name]?.jsonPrimitive?.booleanOrNull

  fun string(name: String): String? = json[name]?.jsonPrimitive?.content
}

/** The configured interpreter: a stock one by `name`, or a `class` from `plugins` (D8). */
fun buildInterpreter(
    config: GaConfig,
    c: InterpreterConfig = config.scheduler.interpreter,
): Interpreter {
  val interpreter =
      when {
        c.className != null ->
            pluginLoader(config).loadClass(c.className).getDeclaredConstructor().newInstance()
                as Interpreter
        c.name == "random" -> RandomInterpreter()
        c.name == "pos" -> PosInterpreter()
        c.name == "pct" || c.name?.matches(Regex("pct\\d+")) == true -> PctInterpreter()
        c.name == "surw" -> SurwInterpreter()
        c.name == "keys" -> Keys(config.scheduler.shapeGroups, config.scheduler.ratings.floor)
        else ->
            throw IllegalArgumentException(
                "scheduler.interpreter: unknown or not yet built interpreter '${c.name}'"
            )
      }
  interpreter.configure(ConfigSection(c.settings))
  return interpreter
}

/**
 * The interpreter's parameter genes with the config's overrides applied, by name. An override
 * naming a gene applies to it; otherwise the most specific `*` pattern that matches does (the one
 * with the most fixed text). A key equal to a gene's name is never a pattern, even if it contains
 * `*`, as thread roles do.
 */
fun effectiveParams(
    params: List<ParamSpec>,
    overrides: Map<String, ParamOverride>,
): Map<String, ParamSpec> {
  val names = params.mapTo(HashSet()) { it.name }
  val patterns =
      overrides.entries
          .filter { (k, _) -> '*' in k && k !in names }
          .sortedByDescending { (k, _) -> k.replace("*", "").length }
          .map { (k, o) -> glob(k) to o }
  return params.associate { p ->
    val o =
        overrides[p.name]
            ?: patterns.firstOrNull { (pattern, _) -> pattern.matches(p.name) }?.second
            ?: return@associate p.name to p
    p.name to
        ParamSpec(
            p.name,
            (o.min ?: p.range.start)..(o.max ?: p.range.endInclusive),
            o.default ?: p.default,
        )
  }
}

/** A `*` pattern, where `*` matches any text. */
internal fun glob(pattern: String) =
    Regex(pattern.split('*').joinToString(".*") { Regex.escape(it) })

/** An interpreter that also sees scheduling calls with one enabled thread. */
interface SeesEveryCall {
  fun single(view: DecisionView)
}
