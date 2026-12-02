package org.pastalab.fray.core.ga.engine

import java.nio.file.Path
import kotlin.io.path.readText

/**
 * §2.5: the deprioritize skill's file. A listed method's rating is 1 − its confidence, an unlisted
 * one's is 1, and a rating's switch weight is `floor + (1 − floor) · rating`, so it is never 0.
 */
class Ratings(val confidence: Map<String, Double>, val floor: Double) {
  fun rating(method: String): Double = confidence[method]?.let { 1 - it } ?: 1.0

  fun switchWeight(rating: Double): Double = switchWeight(rating, floor)

  companion object {
    fun switchWeight(rating: Double, floor: Double): Double = floor + (1 - floor) * rating

    /** The gate keeps the thread that ran last when [draw] falls below 1 − [switchWeight]. */
    fun keeps(draw: Double, switchWeight: Double): Boolean = draw < 1 - switchWeight

    /** `keys`'s stickiness for the thread that ran last, with its event's switch weight. */
    fun stickiness(lambda: Double, switchWeight: Double): Double = lambda / switchWeight

    fun load(path: Path, floor: Double): Ratings = parse(path.readText(), floor)

    /** One method and its confidence per line; `#` starts a comment, on its own line or after. */
    fun parse(text: String, floor: Double): Ratings {
      val entries = LinkedHashMap<String, Double>()
      for ((i, raw) in text.removePrefix("\uFEFF").lines().withIndex()) {
        val line = raw.substringBefore('#').trim()
        if (line.isEmpty()) continue
        val parts = line.split(Regex("\\s+"))
        val c = parts.getOrNull(1)?.toDoubleOrNull()
        require(parts.size == 2 && c != null && c > 0 && c <= 1) {
          "ratings line ${i + 1}: expected a method and a confidence in (0, 1], got '$line'"
        }
        require(parts[0] !in entries) { "ratings line ${i + 1}: ${parts[0]} is listed twice" }
        entries[parts[0]] = c
      }
      return Ratings(entries, floor)
    }
  }
}
