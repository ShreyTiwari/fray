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

object GaConfigLoader {
  private val ENGINE_OWNED =
      listOf("--scheduler", "-i", "--iter", "-o", "--output", "-t", "--timeout", "-m", "--memory")

  fun load(path: Path): GaConfig {
    val element = Json.parseToJsonElement(path.readText())
    checkKeys(element, GaConfig.serializer().descriptor, "")
    val config =
        try {
          Json.decodeFromJsonElement(GaConfig.serializer(), element)
        } catch (e: SerializationException) {
          throw IllegalArgumentException("$path: ${e.message}", e)
        }
    return validate(withDerivedDefaults(config))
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
                islands = s.islands.ifEmpty { listOf(IslandConfig(c.task.resources.cores)) },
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
    val islands = s.islands.sumOf { it.count }
    require(islands <= c.task.resources.cores) {
      "scheduler.islands: $islands islands exceed task.resources.cores (${c.task.resources.cores})"
    }
    return c
  }
}
