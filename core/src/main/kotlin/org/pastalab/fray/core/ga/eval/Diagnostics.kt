package org.pastalab.fray.core.ga.eval

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Writes one JSON line to `<report>/ga/diagnostics.jsonl` every [everyRuns] runs. */
class Diagnostics(
    private val campaign: Campaign,
    private val report: Path,
    private val everyRuns: Int,
    private val extra: JsonObjectBuilder.() -> Unit = {},
) {
  private val start = System.nanoTime()
  private val lastFeatures = HashMap<String, Int>()

  fun afterRun() {
    if (campaign.runs % everyRuns == 0L) write()
  }

  /** Writes one line now; with the GA engine, at the end of each generation. */
  fun write() {
    val line = buildJsonObject {
      put("runs", campaign.runs)
      put("wall_s", (System.nanoTime() - start) / 1e9)
      putJsonObject("evaluators") {
        for (name in campaign.evaluators.keys) {
          putJsonObject(name) {
            val features = campaign.features(name)
            put("features", features)
            put("new", features - (lastFeatures.put(name, features) ?: 0))
            put("status", campaign.status(name).name.lowercase())
            put("next_run_new_prob", campaign.nextRunNewProb(name))
            put("chao2", campaign.chao2(name))
            val means = campaign.meanValues(name)
            if (means.isNotEmpty())
                putJsonObject("values") { means.forEach { (k, v) -> put(k, v) } }
          }
        }
      }
      extra()
    }
    (report / "ga").createDirectories()
    (report / "ga" / "diagnostics.jsonl").toFile().appendText("$line\n")
  }
}
