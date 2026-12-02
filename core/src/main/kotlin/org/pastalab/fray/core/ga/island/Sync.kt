package org.pastalab.fray.core.ga.island

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.pastalab.fray.core.ga.config.GaConfig
import org.pastalab.fray.core.ga.config.InterpreterConfig
import org.pastalab.fray.core.ga.engine.RunRecord
import org.pastalab.fray.core.ga.eval.Campaign
import org.pastalab.fray.core.ga.eval.Extracted
import org.pastalab.fray.core.ga.genome.Genome

/** An individual moving to the island that owns its niche: its genome, run and extracts. */
@Serializable
data class Migrant(val genome: Genome, val record: RunRecord, val extracts: Map<String, Extracted>)

/**
 * §1.6 for island [index] (D13): islands share feature counts and migrants through files under
 * `<campaign>/sync/island-<i>/`. [groups] holds every island's migration group, by index.
 */
class Sync(private val campaign: Path, val index: Int, groups: List<String>) {
  private val islands = groups.size

  /** The islands of this island's migration group, this one included. */
  val group: List<Int> = groups.indices.filter { groups[it] == groups[index] }

  var sent = 0
    private set

  val sentTo = sortedMapOf<Int, Int>()

  var taken = 0
    private set

  private val written = AtomicLong()

  /** The members of the group still running: one that has finished owns nothing. */
  private var live: List<Int> = group

  fun dir(island: Int): Path = campaign / "sync" / "island-$island"

  /** Drops from the partition the islands of the group that have finished. */
  fun refresh() {
    live = group.filter { it == index || !(dir(it) / "state.json").exists() }
  }

  /** The island of this group that owns the niche whose descriptor hashes to [hash]. */
  fun ownerOf(hash: Int): Int = live[Math.floorMod(hash, live.size)]

  fun owns(hash: Int): Boolean = ownerOf(hash) == index

  /** Publishes this island's feature counts, and makes every other island's count in [c]. */
  fun shareCounts(c: Campaign) {
    write(
        dir(index) / "counts.json",
        buildJsonObject {
              put("runs", c.runs)
              putJsonObject("counts") {
                for ((evaluator, counts) in c.ownCounts()) {
                  putJsonObject(evaluator) { counts.forEach { (f, n) -> put(f.toString(), n) } }
                }
              }
            }
            .toString(),
    )
    val others = HashMap<String, HashMap<Long, Int>>()
    var runs = 0L
    for (j in 0 until islands) {
      if (j == index) continue
      val file = dir(j) / "counts.json"
      if (!file.exists()) continue
      val published = Json.parseToJsonElement(file.readText()).jsonObject
      runs += published.getValue("runs").jsonPrimitive.long
      for ((evaluator, counts) in published.getValue("counts").jsonObject) {
        val into = others.getOrPut(evaluator) { HashMap() }
        for ((f, n) in counts.jsonObject) into.merge(f.toLong(), n.jsonPrimitive.int, Int::plus)
      }
    }
    c.setExternal(others, runs)
  }

  /** Puts [migrant] in island [to]'s inbox. */
  fun send(migrant: Migrant, to: Int) {
    write(
        dir(to) / "inbox" / "$index-${written.getAndIncrement()}.json",
        JSON.encodeToString(Migrant.serializer(), migrant),
    )
    sent++
    sentTo.merge(to, 1, Int::plus)
  }

  /** Files in the inbox that could not be read, set aside as `.bad`. */
  var unreadable = 0
    private set

  /** The migrants in this island's inbox, which it takes out. */
  fun take(): List<Migrant> {
    val inbox = dir(index) / "inbox"
    if (!inbox.exists()) return emptyList()
    return inbox.listDirectoryEntries("*.json").sorted().mapNotNull { file ->
      try {
        JSON.decodeFromString(Migrant.serializer(), file.readText()).also {
          Files.delete(file)
          taken++
        }
      } catch (e: Exception) {
        Files.move(file, file.resolveSibling("${file.fileName}.bad"))
        unreadable++
        null
      }
    }
  }

  /** Writes [name] in this island's directory, for the launcher. */
  fun writeOwn(name: String, text: String) = write(dir(index) / name, text)

  /** Writes [text] to [target] whole: through a file of this island's, renamed into place. */
  private fun write(target: Path, text: String) {
    target.parent.createDirectories()
    val tmp = dir(index) / ".tmp-${written.getAndIncrement()}"
    tmp.parent.createDirectories()
    tmp.writeText(text)
    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
  }

  companion object {
    private val JSON = Json { allowStructuredMapKeys = true }

    /**
     * The hash that decides a niche's owner: of the descriptor without its `quantiles` parts, whose
     * buckets follow each island's own population.
     */
    fun ownership(descriptor: List<Any?>, by: List<String>): Int =
        descriptor.filterIndexed { i, _ -> !by[i].contains(":quantiles(") }.hashCode()

    /**
     * An island's migration group: islands decode a genome alike and sort runs into the same niches
     * when they share the interpreter and its settings, the ratings file and use, and the niche
     * definition.
     */
    fun groupOf(c: GaConfig): String {
      val s = c.scheduler
      return buildJsonArray {
            add(Json.encodeToJsonElement(InterpreterConfig.serializer(), s.interpreter))
            add(JsonPrimitive(s.ratings.file))
            add(JsonPrimitive(s.ratings.use.name))
            add(JsonPrimitive(s.ratings.floor))
            add(JsonPrimitive(s.niches.by!!.joinToString(",")))
          }
          .toString()
    }
  }
}
