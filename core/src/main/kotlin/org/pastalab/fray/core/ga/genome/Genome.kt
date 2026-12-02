package org.pastalab.fray.core.ga.genome

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.pastalab.fray.core.ga.interp.GenomeView
import org.pastalab.fray.core.ga.interp.ParamSpec
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.fnv1a

/** Parameter genes plus random draws (§1.2). A draw not set explicitly comes from its source. */
@Serializable
data class Genome(
    val params: Map<String, Double> = emptyMap(),
    val sources: List<DrawSource> = emptyList(),
    val draws: Map<DrawKey, Double> = emptyMap(),
    val pinned: Set<DrawKey> = emptySet(),
) {
  fun draw(key: DrawKey): Double {
    draws[key]?.let {
      return it
    }
    val source =
        sources.firstOrNull { it.scope.matches(key) }
            ?: throw IllegalStateException("No draw source covers $key")
    return Draws.unit(Draws.mix(source.seed, Draws.encode(key)))
  }

  /**
   * This genome with [original]'s runtime draws (`Named("rt", i)`: hash codes, spurious wake-ups),
   * for an import of a run decoded from [original], whose trace does not record them.
   */
  fun withRuntimeOf(original: Genome): Genome {
    val source = original.sources.firstOrNull { it.scope.matches(DrawKey.Named(RUNTIME, 0)) }
    val runtime = original.draws.filterKeys { it is DrawKey.Named && it.name == RUNTIME }
    return copy(
        sources =
            listOfNotNull(source?.let { DrawSource(Scope.Named(RUNTIME), it.seed) }) + sources,
        draws = draws + runtime,
    )
  }

  fun toJson(): String = JSON.encodeToString(serializer(), this)

  companion object {
    /** The name of the draws that stand in for Fray's own randomness (D10). */
    const val RUNTIME = "rt"

    private val JSON = Json { allowStructuredMapKeys = true }

    fun fromJson(text: String): Genome = JSON.decodeFromString(serializer(), text)
  }
}

@Serializable data class DrawSource(val scope: Scope, val seed: Long)

/** Which draw keys a source supplies. */
@Serializable
sealed interface Scope {
  fun matches(key: DrawKey): Boolean

  @Serializable
  @SerialName("all")
  data object All : Scope {
    override fun matches(key: DrawKey) = true
  }

  @Serializable
  @SerialName("positions")
  data class Positions(val from: Int, val until: Int = Int.MAX_VALUE) : Scope {
    override fun matches(key: DrawKey) = key is DrawKey.Position && key.i >= from && key.i < until
  }

  @Serializable
  @SerialName("named")
  data class Named(val name: String) : Scope {
    override fun matches(key: DrawKey) = key is DrawKey.Named && key.name == name
  }

  @Serializable
  @SerialName("events")
  data class Events(val thread: String? = null, val resource: String? = null) : Scope {
    override fun matches(key: DrawKey) =
        key is DrawKey.Event &&
            (thread == null || key.id.thread.spawnPath == thread) &&
            (resource == null || key.id.resource?.name == resource)
  }

  /** Event keys of these events: a prefix of a run, for crossover. */
  @Serializable
  @SerialName("event_ids")
  data class EventIds(val ids: Set<EventId>) : Scope {
    override fun matches(key: DrawKey) = key is DrawKey.Event && key.id in ids
  }

  /** Keys both scopes match. */
  @Serializable
  @SerialName("and")
  data class And(val left: Scope, val right: Scope) : Scope {
    override fun matches(key: DrawKey) = left.matches(key) && right.matches(key)
  }
}

@Serializable
sealed interface DrawKey {
  /** The i-th draw of the run, as Fest records them. */
  @Serializable @SerialName("position") data class Position(val i: Int) : DrawKey

  /** An event's identity and its redraw count (§2.3). */
  @Serializable
  @SerialName("event")
  data class Event(val id: EventId, val attempt: Int = 0) : DrawKey

  /** Anything else, e.g. PCT's i-th change point. */
  @Serializable @SerialName("named") data class Named(val name: String, val i: Int) : DrawKey
}

/** SplitMix64 over an explicit encoding of the key, so draws are the same in every JVM. */
object Draws {
  fun mix(a: Long, b: Long): Long = splitMix(a xor splitMix(b))

  fun splitMix(x: Long): Long {
    var z = x + -0x61c8864680b583ebL
    z = (z xor (z ushr 30)) * -0x40a7b892e31b1a47L
    z = (z xor (z ushr 27)) * -0x6b2fb644ecceee15L
    return z xor (z ushr 31)
  }

  /** The top 52 bits as a double strictly inside (0, 1); with 53, all bits set would round to 1. */
  fun unit(h: Long): Double = ((h ushr 12).toDouble() + 0.5) * TWO_POW_MINUS_52

  /** The smallest and largest values [unit] gives. */
  val MIN = unit(0L)
  val MAX = unit(-1L)

  fun encode(key: DrawKey): Long =
      when (key) {
        is DrawKey.Position -> fold(1, key.i.toLong())
        is DrawKey.Event -> fold(fold(2, encode(key.id)), key.attempt.toLong())
        is DrawKey.Named -> fold(fold(3, fnv1a(key.name)), key.i.toLong())
      }

  private fun encode(id: EventId): Long {
    var h = fold(fnv1a(id.thread.spawnPath), fnv1a(id.thread.name))
    h = fold(h, fnv1a(id.site.method))
    h = fold(h, (id.site.line ?: -1).toLong())
    h = fold(h, fnv1a(id.op.name))
    h =
        id.resource?.let { fold(fold(h, fnv1a(it.kind.name)), fnv1a(it.name)) }
            ?: fold(h, NO_RESOURCE)
    return fold(h, id.k.toLong())
  }

  private fun fold(h: Long, x: Long) = splitMix(h xor x)

  private const val NO_RESOURCE = 0x5eed_0000_0000_0001L
  private const val TWO_POW_MINUS_52 = 1.0 / (1L shl 52)
}

/**
 * A genome as an interpreter reads it. Every key consulted goes into [log], which the decoder
 * replaces at each decision.
 */
class GenomeReader(val genome: Genome, private val specOf: (String) -> ParamSpec?) : GenomeView {
  constructor(genome: Genome, specs: Map<String, ParamSpec>) : this(genome, specs::get)

  var log: MutableList<DrawKey> = ArrayList()

  override fun param(name: String): Double =
      genome.params[name]
          ?: specOf(name)?.default
          ?: throw IllegalArgumentException("Unknown parameter gene '$name'")

  override fun draw(key: DrawKey): Double = genome.draw(key).also { log.add(key) }

  override fun isPinned(key: DrawKey): Boolean = key in genome.pinned
}
