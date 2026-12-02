package org.pastalab.fray.core.ga

import kotlinx.serialization.Serializable
import org.pastalab.fray.core.ThreadContext
import org.pastalab.fray.core.ga.config.RatingsUse
import org.pastalab.fray.core.ga.engine.Engine
import org.pastalab.fray.core.ga.engine.Planned
import org.pastalab.fray.core.ga.engine.Ratings
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.GenomeRandom
import org.pastalab.fray.core.ga.genome.GenomeReader
import org.pastalab.fray.core.ga.interp.DecisionView
import org.pastalab.fray.core.ga.interp.SeesEveryCall
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.ThreadId
import org.pastalab.fray.core.randomness.ControlledRandom
import org.pastalab.fray.core.randomness.Randomness
import org.pastalab.fray.core.scheduler.Scheduler

/**
 * The Fray scheduler for the GA, loaded with `--scheduler dynamic --scheduler-name`. `GaInstaller`
 * replaces the instance Fray creates with one attached to the engine.
 */
class GeneticScheduler internal constructor(rand: Randomness, private val run: RunDecoder?) :
    Scheduler(rand) {
  constructor(rand: Randomness) : this(rand, null)

  override fun scheduleNextOperation(
      threads: List<ThreadContext>,
      allThreads: Collection<ThreadContext>,
  ): ThreadContext =
      (run ?: throw IllegalStateException("GeneticScheduler needs -Dfray.ga.config")).choose(
          threads,
          allThreads,
      )

  override fun nextIteration(randomness: Randomness): Scheduler =
      run?.engine?.nextRun() ?: GeneticScheduler(randomness)
}

/** One decision as the determinism check compares it. */
@Serializable
data class DecisionLog(val enabled: List<ThreadId>, val chosen: ThreadId, val ranLast: ThreadId?)

/** Decodes one genome into one run's decisions through the interpreter the engine planned. */
class RunDecoder internal constructor(val engine: Engine, val planned: Planned, val index: Long) {
  val genome: Genome = planned.genome
  private val interpreter = planned.interpreter
  val reader = GenomeReader(genome, planned.specOf)
  internal val started = System.nanoTime()

  /** Fray's own randomness (hash codes, spurious wake-ups) from draws `Named("rt", i)` (D10). */
  internal val runtimeRandom =
      ControlledRandom(
          mutableListOf(),
          mutableListOf(),
          GenomeRandom { genome.draw(DrawKey.Named(Genome.RUNTIME, it)) },
      )

  val decisions = ArrayList<DecisionLog>()

  /** The draw keys the interpreter consulted at each decision. */
  val consulted = ArrayList<List<DrawKey>>()

  private var ranLast: ThreadId? = null
  private val use = engine.ratingUse(planned)
  private val ratings = engine.ratings
  private var step = 0

  /** Draws consulted between decisions, which no decision is credited with. */
  private val between = ArrayList<DrawKey>()

  fun choose(threads: List<ThreadContext>, allThreads: Collection<ThreadContext>): ThreadContext {
    val names = engine.recorder.threads
    names.observe(allThreads)
    if (threads.size == 1) {
      val t = threads[0]
      val id = names.threadId(t)
      val every = interpreter as? SeesEveryCall
      if (every != null) {
        val view =
            DecisionView(
                step,
                mapOf(id to Event(step - 1, engine.recorder.names.pendingOf(t).id)),
                ranLast,
            )
        view.contexts = mapOf(id to t)
        view.allThreads = allThreads
        try {
          every.single(view)
        } catch (e: Throwable) {
          engine.interpreterError(e, this)
        }
      }
      ranLast = id
      return t
    }
    val contexts = LinkedHashMap<ThreadId, ThreadContext>()
    val pending = LinkedHashMap<ThreadId, Event>()
    for (t in threads) {
      val id = names.threadId(t)
      contexts[id] = t
      val event = engine.recorder.names.pendingOf(t).id
      val rating = if (use == RatingsUse.INTERPRETER) ratings!!.rating(event.site.method) else 1.0
      pending[id] = Event(step, event, rating)
    }
    val view = DecisionView(step, pending, ranLast)
    view.contexts = contexts
    view.allThreads = allThreads
    val log = ArrayList<DrawKey>()
    reader.log = log
    between.clear()
    var thread =
        try {
          val chosen = interpreter.choose(view)
          contexts[chosen] ?: throw IllegalStateException("chose $chosen, which is not enabled")
        } catch (e: Throwable) {
          engine.interpreterError(e, this)
          threads[0]
        }
    val replaying = log.any { reader.isPinned(it) }
    val last = ranLast?.let { contexts[it] }
    if (use == RatingsUse.GATE && !replaying && last != null) {
      // §2.5's gate: the thread that ran last keeps running with probability 1 − s.
      val r = ratings!!
      val s = r.switchWeight(r.rating(pending.getValue(ranLast!!).id.site.method))
      // The draw goes into the decision's keys, so that crossover and reset carry or change it; a
      // method the file does not list (s = 1) is never kept, so it takes no draw.
      if (s < 1 && Ratings.keeps(reader.draw(DrawKey.Named("gate", step)), s)) thread = last
    }
    if (engine.epsilon > 0 && !replaying) {
      val u = genome.draw(DrawKey.Named("eps", step))
      if (u < engine.epsilon) {
        thread = threads[minOf((u / engine.epsilon * threads.size).toInt(), threads.size - 1)]
      }
    }
    val id = names.threadId(thread)
    decisions.add(DecisionLog(contexts.keys.toList(), id, ranLast))
    consulted.add(log)
    reader.log = between
    ranLast = id
    step++
    return thread
  }
}
