package org.pastalab.fray.core.ga.interp

import kotlin.math.exp
import kotlin.math.ln
import org.pastalab.fray.core.ThreadContext
import org.pastalab.fray.core.concurrency.operations.NonRacingOperation
import org.pastalab.fray.core.concurrency.operations.RacingOperation
import org.pastalab.fray.core.ga.config.ShapeGroup
import org.pastalab.fray.core.ga.engine.Operator
import org.pastalab.fray.core.ga.engine.Ratings
import org.pastalab.fray.core.ga.engine.Swap
import org.pastalab.fray.core.ga.eval.Need
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Draws
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.GenomeReader
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.ThreadId

/**
 * §2.3: every event gets a key, and the pending event with the smallest key runs, after any event
 * that races with no other. Unpinned keys are `-ln(draw) / (w · λ)`, with λ only for the thread
 * that ran last; an imported (pinned) key is the event's place in the recorded run.
 */
class Keys
@JvmOverloads
constructor(
    private val shapeGroups: List<ShapeGroup> = emptyList(),
    /** The ratings' floor (`scheduler.ratings.floor`), for each event's switch weight. */
    private val ratingsFloor: Double = 0.01,
) : Interpreter, SeesEveryCall {
  override val name = "keys"
  override val needs = setOf(Need.SITES, Need.EVENTS, Need.DECISIONS)
  override val operators: List<Operator> = listOf(Swap(this))
  override val usesRatings = true

  private var delta = 1e-9
  private var maxGroups = 20
  private var weightRange = -6.0..6.0
  private var stickinessRange = -4.0..6.0
  private val groups = LinkedHashSet<String>(shapeGroups.map { it.name })
  private val configured = shapeGroups.map { glob(it.threads.name) to it.name }
  private val groupOf = HashMap<String, String>()

  override val params: List<ParamSpec>
    get() =
        groups.flatMap {
          listOf(
              ParamSpec(weight(it), weightRange, 0.0),
              ParamSpec(stickiness(it), stickinessRange, 0.0),
          )
        }

  override fun configure(settings: ConfigSection?) {
    settings ?: return
    settings.double("delta")?.let { delta = it }
    settings.int("max_groups")?.let { maxGroups = it }
    weightRange =
        (settings.double("log_weight_min") ?: weightRange.start)..(settings.double("log_weight_max")
                ?: weightRange.endInclusive)
    stickinessRange =
        (settings.double("log_stickiness_min") ?: stickinessRange.start)..(settings.double(
                "log_stickiness_max"
            ) ?: stickinessRange.endInclusive)
  }

  private lateinit var genome: GenomeView
  private var imported = false
  private var explicit: Map<DrawKey, Double> = emptyMap()
  private val attempts = HashMap<EventId, Int>()
  private val lastKey = HashMap<ThreadId, Double>()
  private val factors = HashMap<String, Pair<Double, Double>>()

  override fun begin(genome: GenomeView) {
    this.genome = genome
    val g = (genome as? GenomeReader)?.genome
    imported = g?.pinned?.isNotEmpty() == true
    explicit = g?.draws ?: emptyMap()
    attempts.clear()
    lastKey.clear()
    factors.clear()
  }

  private class Candidate(
      val thread: ThreadId,
      val context: ThreadContext?,
      val event: Event,
      val key: Double,
      val drawn: Boolean,
      val pinned: Boolean = false,
  )

  /** A pinned key, the key of an event a recording lacks, or a key drawn from the formula. */
  private fun candidate(thread: ThreadId, event: Event, view: DecisionView): Candidate {
    val draw = DrawKey.Event(event.id, attempts[event.id] ?: 0)
    val context = view.contexts[thread]
    if (genome.isPinned(draw)) {
      return Candidate(thread, context, event, genome.draw(draw), drawn = false, pinned = true)
    }
    if (imported && DrawKey.Event(event.id) !in explicit) {
      return Candidate(thread, context, event, (lastKey[thread] ?: 0.0) + delta, false)
    }
    val (w, lambda) = factors(thread)
    // λ = stickiness / s (§2.3): a rated event's thread keeps running longer.
    val stick =
        if (thread != view.ranLast) 1.0
        else Ratings.stickiness(lambda, Ratings.switchWeight(event.rating, ratingsFloor))
    val key = -ln(genome.draw(draw)) / (w * stick)
    return Candidate(thread, context, event, key, true)
  }

  /**
   * Written as plain loops: on Fray's JDK, the JIT compiled an equivalent chain of `filter`,
   * `ifEmpty` and `minWith` so that a local read as null about once per campaign.
   */
  override fun choose(decision: DecisionView): ThreadId {
    val candidates = ArrayList<Candidate>(decision.pending.size)
    for ((t, e) in decision.pending) candidates.add(candidate(t, e, decision))
    var nonRacing: Candidate? = null
    var any: Candidate? = null
    for (c in candidates) {
      val first =
          c.drawn && c.event.id.op != Op.YIELD && c.context?.pendingOperation is NonRacingOperation
      if (first && (nonRacing == null || before(c, nonRacing))) nonRacing = c
      if (any == null || before(c, any)) any = c
    }
    val chosen = nonRacing ?: any!!
    if (nonRacing == null) redrawRacing(candidates, chosen)
    ran(chosen)
    return chosen.thread
  }

  /** The smaller key wins; on equal keys, Fray's thread index. */
  private fun before(a: Candidate, b: Candidate): Boolean =
      a.key < b.key || (a.key == b.key && (a.context?.index ?: 0) < (b.context?.index ?: 0))

  override fun single(view: DecisionView) {
    if (!imported) return
    val (thread, event) = view.pending.entries.single()
    val c = candidate(thread, event, view)
    if (c.pinned) next(event.id)
    lastKey[thread] = c.key
  }

  /** POS's reset rule: unpinned pending events that race with the chosen one take a new draw. */
  private fun redrawRacing(candidates: List<Candidate>, chosen: Candidate) {
    if (chosen.event.id.op == Op.YIELD) return
    val op = chosen.context?.pendingOperation ?: return
    for (c in candidates) {
      if (c === chosen || !c.drawn || c.event.id.op == Op.YIELD) continue
      if ((c.context?.pendingOperation as? RacingOperation)?.isRacing(op) == true) next(c.event.id)
    }
  }

  /** A drawn event takes a new draw once it runs; a pinned one moves to its next scheduling. */
  private fun ran(c: Candidate) {
    if (c.drawn || c.pinned) next(c.event.id)
    lastKey[c.thread] = c.key
  }

  private fun next(id: EventId) {
    attempts.merge(id, 1, Int::plus)
  }

  /**
   * The divisor `w · λ` of [thread]'s unpinned keys under [genome], with λ if it [ranLast], divided
   * by the switch weight of its event's [rating]; genes the genome lacks take their defaults from
   * [specOf].
   */
  @JvmOverloads
  fun factor(
      genome: Genome,
      thread: ThreadId,
      ranLast: Boolean,
      specOf: (String) -> ParamSpec?,
      rating: Double = 1.0,
  ): Double {
    val group = group(thread.name)
    fun gene(name: String) = genome.params[name] ?: specOf(name)?.default ?: 0.0
    if (!ranLast) return exp(gene(weight(group)))
    val stick =
        Ratings.stickiness(exp(gene(stickiness(group))), Ratings.switchWeight(rating, ratingsFloor))
    return exp(gene(weight(group))) * stick
  }

  private fun factors(thread: ThreadId): Pair<Double, Double> {
    val group = group(thread.name)
    return factors.getOrPut(group) {
      exp(genome.param(weight(group))) to exp(genome.param(stickiness(group)))
    }
  }

  /** A configured group whose pattern matches the thread's name, else one group per role. */
  private fun group(threadName: String): String =
      groupOf.getOrPut(threadName) {
        configured.firstOrNull { (pattern, _) -> pattern.matches(threadName) }?.second
            ?: when {
              threadName in groups -> threadName
              groups.size < maxGroups -> threadName.also { groups.add(it) }
              else -> OTHER.also { groups.add(it) }
            }
      }

  /**
   * Pins each recorded event's draws so that decoding reproduces the run: the j-th time an event
   * was scheduled, at the g-th scheduling call, `Event(id, j)` is pinned to g. An event pending
   * after its last scheduling (never run, or woken and not run again) is pinned, at its next
   * attempt, to after the last call. Values are scaled into (0, 1).
   */
  override fun importRun(trace: RunTrace): Genome {
    val calls = trace.schedule.size
    val scale = calls + 2.0
    val draws = LinkedHashMap<DrawKey, Double>()
    val times = HashMap<EventId, Int>()
    trace.schedule.forEachIndexed { g, id ->
      val j = times.merge(id, 1, Int::plus)!! - 1
      draws[DrawKey.Event(id, j)] = (g + 1) / scale
    }
    for (d in trace.decisions) {
      for (e in d.pending.values) {
        draws.putIfAbsent(DrawKey.Event(e.id, times[e.id] ?: 0), (calls + 1) / scale)
      }
    }
    return Genome(sources = listOf(DrawSource(Scope.All, 0)), draws = draws, pinned = draws.keys)
  }

  companion object {
    private const val OTHER = "other"

    fun weight(group: String) = "shape.$group.logWeight"

    fun stickiness(group: String) = "shape.$group.logStickiness"

    /**
     * The child of [parent] in which events [a] and [b], both pending at one decision, exchange
     * their keys there and for [span] later redraws, so their order there reverses. [factorA] and
     * [factorB] are their keys' divisors at that decision (see [factor]); each draw keeps whether
     * it is pinned.
     */
    @JvmStatic
    fun swap(
        parent: Genome,
        a: DrawKey.Event,
        b: DrawKey.Event,
        span: Int,
        factorA: Double,
        factorB: Double,
    ): Genome {
      val draws = LinkedHashMap(parent.draws)
      for (j in 0..span) {
        val x = DrawKey.Event(a.id, a.attempt + j)
        val y = DrawKey.Event(b.id, b.attempt + j)
        val kx = key(parent, x, factorA)
        val ky = key(parent, y, factorB)
        draws[x] = value(parent, x, ky, factorA)
        draws[y] = value(parent, y, kx, factorB)
      }
      return parent.copy(draws = draws)
    }

    /** The key [draw] gives an event whose unpinned keys are divided by [factor]. */
    private fun key(genome: Genome, draw: DrawKey, factor: Double) =
        if (draw in genome.pinned) genome.draw(draw) else -ln(genome.draw(draw)) / factor

    /** The draw that gives such an event the key [key], kept inside (0, 1). */
    private fun value(genome: Genome, draw: DrawKey, key: Double, factor: Double) =
        if (draw in genome.pinned) key else exp(-key * factor).coerceIn(Draws.MIN, Draws.MAX)
  }
}
