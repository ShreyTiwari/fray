package org.pastalab.fray.core.ga.interp

import kotlin.math.roundToInt
import org.pastalab.fray.core.ga.eval.Need
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.GenomeRandom
import org.pastalab.fray.core.ga.trace.ThreadId
import org.pastalab.fray.core.randomness.ControlledRandom
import org.pastalab.fray.core.randomness.Randomness
import org.pastalab.fray.core.scheduler.PCTScheduler
import org.pastalab.fray.core.scheduler.POSScheduler
import org.pastalab.fray.core.scheduler.RandomScheduler
import org.pastalab.fray.core.scheduler.SURWScheduler
import org.pastalab.fray.core.scheduler.Scheduler

/**
 * A Fray scheduler as an interpreter: it reads its i-th random number from the draw `Position(i)`,
 * and its cross-run state carries over from one run to the next.
 */
abstract class FrayAdapter : Interpreter, SeesEveryCall {
  override val params: List<ParamSpec>
    get() = emptyList()

  override val needs: Set<Need>
    get() = emptySet()

  protected var scheduler: Scheduler? = null

  /** The scheduler for the next run, given the last run's. */
  protected abstract fun next(previous: Scheduler?, rand: Randomness, genome: GenomeView): Scheduler

  override fun begin(genome: GenomeView) {
    val rand =
        ControlledRandom(
            mutableListOf(),
            mutableListOf(),
            GenomeRandom { genome.draw(DrawKey.Position(it)) },
        )
    scheduler = next(scheduler, rand, genome)
  }

  override fun choose(decision: DecisionView): ThreadId {
    val chosen =
        scheduler!!.scheduleNextOperation(decision.contexts.values.toList(), decision.allThreads)
    return decision.contexts.entries.first { it.value === chosen }.key
  }

  /** A scheduling call with one enabled thread, which SURW needs to see to track threads. */
  override fun single(view: DecisionView) {
    scheduler?.scheduleNextOperation(view.contexts.values.toList(), view.allThreads)
  }
}

class RandomInterpreter : FrayAdapter() {
  override val name = "random"

  override fun next(previous: Scheduler?, rand: Randomness, genome: GenomeView) =
      previous?.nextIteration(rand) ?: RandomScheduler(rand)
}

class PosInterpreter : FrayAdapter() {
  override val name = "pos"

  override fun next(previous: Scheduler?, rand: Randomness, genome: GenomeView) =
      previous?.nextIteration(rand) ?: POSScheduler(rand)
}

class SurwInterpreter : FrayAdapter() {
  override val name = "surw"

  override fun next(previous: Scheduler?, rand: Randomness, genome: GenomeView) =
      previous?.nextIteration(rand) ?: SURWScheduler(rand)
}

/**
 * PCT with its depth as a parameter gene. PCT places change points within an expected number of
 * steps: `settings.max_step`, or else the first run's length, kept from then on so that a genome
 * decodes to the same run every time.
 */
class PctInterpreter : FrayAdapter() {
  override val name = "pct"
  override val params = listOf(ParamSpec("depth", 1.0..10.0, 3.0))
  /** The expected step count in use, for a hall-of-fame entry to replay with. */
  var maxStep: Int? = null
    private set

  override fun configure(settings: ConfigSection?) {
    maxStep = settings?.int("max_step")?.takeIf { it > 0 }
  }

  override fun next(previous: Scheduler?, rand: Randomness, genome: GenomeView): Scheduler {
    if (maxStep == null && previous is PCTScheduler && previous.currentStep > 0) {
      maxStep = previous.currentStep
    }
    return PCTScheduler(rand, genome.param("depth").roundToInt(), maxStep ?: 0)
  }
}
