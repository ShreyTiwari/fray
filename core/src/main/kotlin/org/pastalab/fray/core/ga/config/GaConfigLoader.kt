package org.pastalab.fray.core.ga.config

import java.nio.file.Path
import kotlin.io.path.readText
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.pastalab.fray.core.ga.genome.Draws

object GaConfigLoader {
  private val BASELINE = Regex("random|pos|surw|pct\\d*")
  private val EVALUATOR_BUCKETING = Regex("exact|log2|width\\([1-9]\\d*\\)")
  private val BUCKETING = Regex("exact|log2|width\\([0-9.eE+-]+\\)|quantiles\\(\\d+\\)")

  private val ENGINE_OWNED =
      listOf("--scheduler", "-i", "--iter", "-o", "--output", "-t", "--timeout", "-m", "--memory")

  fun load(path: Path): GaConfig = finish(decode(Json.parseToJsonElement(path.readText()), path))

  /** Island [island]'s config (§1.6). */
  fun load(path: Path, island: Int): GaConfig = islands(path)[island]

  /**
   * Every island's config, in the order of `scheduler.islands` expanded by count: the campaign's,
   * with the island's `interpreter` in place of the campaign's, its `operators` and `ratings`
   * merged into the campaign's, only its `objectives` as objectives, and its own seed.
   */
  fun islands(path: Path): List<GaConfig> {
    val element = Json.parseToJsonElement(path.readText()).jsonObject
    val campaign = finish(decode(element, path))
    val raw =
        (element["scheduler"] as? JsonObject)?.get("islands") as? JsonArray
            ?: JsonArray(
                listOf(JsonObject(mapOf("count" to JsonPrimitive(campaign.task.resources.cores))))
            )
    val overrides =
        raw.flatMap { o -> List(o.jsonObject.getValue("count").jsonPrimitive.int) { o.jsonObject } }
    return overrides.mapIndexed { i, o ->
      val c = decode(merged(element, o), path)
      val objectives = (o["objectives"] as? JsonArray)?.map { it.jsonPrimitive.content }?.toSet()
      finish(
          c.copy(
              evaluators =
                  objectives?.let { names ->
                    c.evaluators.map {
                      it.copy(role = if (it.name in names) Role.OBJECTIVE else Role.MEASURE)
                    }
                  } ?: c.evaluators,
              // Each island its own seed; a single island keeps the campaign's.
              scheduler =
                  if (overrides.size == 1) c.scheduler
                  else c.scheduler.copy(seed = Draws.mix(c.scheduler.seed, i.toLong())),
          )
      )
    }
  }

  private fun decode(element: JsonElement, path: Path): GaConfig {
    checkKeys(element, GaConfig.serializer().descriptor, "")
    return try {
      Json.decodeFromJsonElement(GaConfig.serializer(), element)
    } catch (e: SerializationException) {
      throw IllegalArgumentException("$path: ${e.message}", e)
    }
  }

  private fun finish(c: GaConfig) = validate(withDerivedDefaults(c))

  /** The campaign's JSON with island override [o] applied to its scheduler section. */
  private fun merged(element: JsonObject, o: JsonObject): JsonObject {
    val s = (element["scheduler"] as? JsonObject ?: JsonObject(emptyMap())).toMutableMap()
    o["interpreter"]?.let { s["interpreter"] = it }
    o["ratings"]?.let { s["ratings"] = merge(s["ratings"], it) }
    o["operators"]?.let { island ->
      // An operator's `reset: 0.25` means `{share: 0.25}`, so that it merges with an object.
      fun share(name: String, e: JsonElement?) =
          if (name in OPERATORS && e is JsonPrimitive) JsonObject(mapOf("share" to e)) else e
      val campaign = s["operators"] as? JsonObject ?: JsonObject(emptyMap())
      s["operators"] =
          JsonObject(
              campaign +
                  island.jsonObject.mapValues { (k, v) ->
                    merge(share(k, campaign[k]), share(k, v)!!)
                  }
          )
    }
    return JsonObject(element + ("scheduler" to JsonObject(s)))
  }

  private val OPERATORS = setOf("reseed", "reset", "crossover", "swap", "immigrant", "eda")

  /** [b] merged into [a] key by key; where either is not an object, [b]. */
  private fun merge(a: JsonElement?, b: JsonElement): JsonElement {
    if (a !is JsonObject || b !is JsonObject) return b
    return JsonObject(a + b.mapValues { (k, v) -> merge(a[k], v) })
  }

  @OptIn(ExperimentalSerializationApi::class)
  private fun checkKeys(element: JsonElement, descriptor: SerialDescriptor, path: String) {
    if (element is JsonObject && descriptor.kind == StructureKind.CLASS) {
      for ((key, value) in element) {
        val keyPath = if (path.isEmpty()) key else "$path.$key"
        val index = descriptor.getElementIndex(key)
        require(index != CompositeDecoder.UNKNOWN_NAME) { "Unknown config key: $keyPath" }
        checkKeys(value, descriptor.getElementDescriptor(index), keyPath)
      }
    } else if (element is JsonArray && descriptor.kind == StructureKind.LIST) {
      element.forEachIndexed { i, value ->
        checkKeys(value, descriptor.getElementDescriptor(0), "$path[$i]")
      }
    }
  }

  private fun withDerivedDefaults(c: GaConfig): GaConfig {
    val s = c.scheduler
    val firstObjective = c.evaluators.firstOrNull { it.role == Role.OBJECTIVE }?.name
    val niches =
        NichesConfig(
            by = s.niches.by ?: listOfNotNull("outcome", firstObjective?.let { "minhash($it)" }),
            max = s.niches.max ?: (s.population.size / 4),
        )
    return c.copy(
        scheduler =
            s.copy(
                niches = niches,
                seeding =
                    if (s.seeding.imports.isEmpty()) SeedingConfig(c.task.inputs.recordings)
                    else s.seeding,
                ratings = s.ratings.copy(file = s.ratings.file ?: c.task.inputs.ratings),
                islands = s.islands ?: listOf(IslandConfig(c.task.resources.cores)),
            )
    )
  }

  private fun validate(c: GaConfig): GaConfig {
    for (option in c.task.program.fray) {
      require(ENGINE_OWNED.none { option == it || option.startsWith("$it=") }) {
        "task.program.fray: $option is set by the engine"
      }
    }
    val s = c.scheduler
    require(s.niches.max!! <= s.population.size) {
      "scheduler.niches.max (${s.niches.max}) exceeds scheduler.population.size (${s.population.size})"
    }
    require(s.niches.max!! >= 1) {
      "scheduler.niches.max (${s.niches.max}) must be at least 1; by default it is a quarter of " +
          "scheduler.population.size"
    }
    val froms = listOf(s.operators) + s.islands!!.mapNotNull { it.operators }
    for (b in froms.flatMap { it.immigrant.from }) {
      require(BASELINE.matches(b)) {
        "scheduler.operators.immigrant.from: unknown baseline '$b' (random, pos, surw, pct, pct<depth>)"
      }
    }
    val ratings = listOf(s.ratings) + s.islands!!.mapNotNull { it.ratings }
    for (r in ratings) {
      require(r.floor > 0 && r.floor <= 1) {
        "scheduler.ratings.floor (${r.floor}) must be in (0, 1], so that no switch is impossible"
      }
    }
    for (e in c.evaluators) {
      require(e.window >= 1) { "evaluators.${e.name}.window (${e.window}) must be at least 1" }
      require(e.weightFloor > 0) {
        "evaluators.${e.name}.weight_floor (${e.weightFloor}) must be positive"
      }
    }
    val fc = s.failureConstraints
    require(fc.lastEvents >= 1) {
      "scheduler.failure_constraints.last_events (${fc.lastEvents}) must be at least 1"
    }
    require(fc.max >= 1) { "scheduler.failure_constraints.max (${fc.max}) must be at least 1" }
    for (o in froms) {
      require(o.reset.frontierWindow >= 0) {
        "scheduler.operators.reset.frontier_window (${o.reset.frontierWindow}) must not be negative"
      }
    }
    for (e in c.evaluators.filter { it.use == "coverage" }) {
      require(EVALUATOR_BUCKETING.matches(e.bucket)) {
        "evaluators.${e.name}.bucket: unknown bucketing '${e.bucket}' (exact, log2, width(w) with w a positive whole number)"
      }
    }
    val evaluators = c.evaluators.map { it.name }.toSet()
    for (d in s.niches.by!!) {
      val minhash = Regex("minhash\\((.*)\\)").matchEntire(d)
      val parts = d.split(":", limit = 2)
      val bucketing = parts.getOrElse(1) { "exact" }
      when {
        d == "outcome" -> {}
        minhash != null ->
            require(minhash.groupValues[1] in evaluators) {
              "scheduler.niches.by: '$d' names no evaluator"
            }
        else -> {
          require('.' in parts[0] && parts[0].substringBefore('.') in evaluators) {
            "scheduler.niches.by: '$d' is not outcome, minhash(<evaluator>) or <evaluator>.<value>"
          }
          require(BUCKETING.matches(bucketing)) {
            "scheduler.niches.by: unknown bucketing '$bucketing' in '$d' " +
                "(exact, log2, width(w), quantiles(k))"
          }
        }
      }
    }
    require(s.islands!!.isNotEmpty()) { "scheduler.islands lists no island" }
    require(s.migrateEveryRuns >= 1) {
      "scheduler.migrate_every_runs (${s.migrateEveryRuns}) must be at least 1"
    }
    for (island in s.islands!!) {
      require(island.count >= 1) { "scheduler.islands: count (${island.count}) must be at least 1" }
      for (o in island.objectives ?: emptyList()) {
        require(o in evaluators) { "scheduler.islands: objective '$o' names no evaluator" }
      }
    }
    val islands = s.islands!!.sumOf { it.count }
    require(islands <= c.task.resources.cores) {
      "scheduler.islands: $islands islands exceed task.resources.cores (${c.task.resources.cores})"
    }
    return c
  }
}
