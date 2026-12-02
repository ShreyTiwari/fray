package org.pastalab.fray.core.ga.engine

import java.util.Random
import org.pastalab.fray.core.ga.eval.CampaignView
import org.pastalab.fray.core.ga.eval.Evaluator
import org.pastalab.fray.core.ga.eval.Extracted
import org.pastalab.fray.core.ga.eval.Need
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.interp.DecisionView
import org.pastalab.fray.core.ga.interp.GenomeView
import org.pastalab.fray.core.ga.interp.Interpreter
import org.pastalab.fray.core.ga.interp.ParamSpec
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.ThreadId

/** One parameter gene, `g` in [0, 1], and no decisions of its own. */
open class StubInterpreter : Interpreter {
  override val name = "stub"
  override val params = listOf(ParamSpec("g", 0.0..1.0, 0.5))

  override fun begin(genome: GenomeView) {}

  override fun choose(decision: DecisionView): ThreadId = decision.pending.keys.first()
}

/** A stub that imports every run as [IMPORTED]. */
class ImportingStub : StubInterpreter() {
  override fun importRun(trace: RunTrace): Genome = IMPORTED

  companion object {
    val IMPORTED = Genome(sources = listOf(DrawSource(Scope.All, 99)))
  }
}

/** A stub that declares an operator which always throws. */
class ThrowingOperatorStub : StubInterpreter() {
  override val operators: List<Operator> =
      listOf(
          object : Operator {
            override val name = "boom"
            override val arity = 1
            override val needs = emptySet<OperatorInput>()

            override fun apply(parents: List<Individual>, rng: Random): Genome =
                throw IllegalStateException("boom")
          }
      )
}

/** An evaluator that throws on every third run. */
class ThrowingEvaluator : Evaluator {
  private var calls = 0
  override val name = "throwing"
  override val needs = emptySet<Need>()

  override fun extract(trace: RunTrace): Extracted {
    if (++calls % 3 == 0) throw IllegalStateException("third run")
    return Extracted()
  }

  override fun score(run: Extracted, campaign: CampaignView) = emptyMap<String, Double>()
}

/** A stub whose parameter genes grow, as `keys` adds genes when it meets a new thread role. */
class GrowingStub : StubInterpreter() {
  private val extra = ArrayList<ParamSpec>()
  override val params: List<ParamSpec>
    get() = super.params + extra

  fun grow() {
    extra.add(ParamSpec("h${extra.size}", -6.0..6.0, 0.0))
  }
}
