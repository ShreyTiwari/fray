package org.pastalab.fray.core.ga.engine

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlin.io.path.writeText
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.pastalab.fray.core.ga.config.ConstraintConfig
import org.pastalab.fray.core.ga.config.InterpreterConfig
import org.pastalab.fray.core.ga.genome.Genome

/** A distinct bug: the genome that found it, and the interpreter that decodes the genome. */
@Serializable
data class HallEntry(
    val signature: String,
    val run: Long,
    @SerialName("wall_s") val wallS: Double,
    val interpreter: InterpreterConfig,
    val genome: Genome,
    /** Fray's recording of the run, when Fray saved one (in explore mode, only the first bug's). */
    val recording: String? = null,
    /** D14's ordering constraints from the failing run, for a `constraints` evaluator. */
    val constraints: Map<String, ConstraintConfig> = emptyMap(),
)

/** Every distinct bug found, one entry per signature, written to `<dir>/<n>.json`. */
class HallOfFame(private val dir: Path?) {
  val entries = LinkedHashMap<String, HallEntry>()

  /** Keeps [entry] if its signature is new, and says whether it was. */
  fun record(entry: HallEntry): Boolean {
    if (entry.signature in entries) return false
    dir?.let {
      it.createDirectories()
      (it / "${entries.size}.json").writeText(JSON.encodeToString(HallEntry.serializer(), entry))
    }
    entries[entry.signature] = entry
    return true
  }

  companion object {
    val JSON = Json { allowStructuredMapKeys = true }
  }
}
