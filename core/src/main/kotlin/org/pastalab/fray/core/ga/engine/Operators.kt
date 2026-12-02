package org.pastalab.fray.core.ga.engine

import java.util.Random
import org.pastalab.fray.core.ga.eval.Attribution
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Draws
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.interp.Keys
import org.pastalab.fray.core.ga.interp.ParamSpec

enum class OperatorInput {
  UNPINNED_PARENT,
  TWO_DISTINCT_PARENTS,
  BASELINES,
  RACES,
  CONSULTED,
}

/** What an operator may ask the engine: gene specs, and how many runs had a feature. */
class OperatorContext(
    val specOf: (String) -> ParamSpec?,
    val runsWith: (Attribution) -> Int,
)

/** §1.5: makes one child from its parents. */
interface Operator {
  val name: String
  val arity: Int
  val needs: Set<OperatorInput>

  fun apply(parents: List<Individual>, rng: Random): Genome

  /** Gives an operator the engine's context; operators an interpreter declares receive it here. */
  fun bind(context: OperatorContext) {}
}

private fun fresh(rng: Random) = Draws.unit(rng.nextLong())

/**
 * The parent's genome with only the explicit draws its run used (consulted or pinned), so that a
 * line of `reset` or `swap` children does not accumulate draws no run reads.
 */
internal fun usedDraws(parent: Individual): Genome {
  val consulted = parent.run.consulted.flatten().toHashSet()
  val genome = parent.genome
  return genome.copy(draws = genome.draws.filterKeys { it in consulted || it in genome.pinned })
}

/**
 * Decision steps that fixed the parent's rarest new features or settled directed parts it missed,
 * rarest first.
 */
private fun aimed(parent: Individual, runsWith: (Attribution) -> Int): List<Int> =
    (parent.run.attributions + parent.run.missed)
        .filter { it.decidedAt != null }
        .sortedBy(runsWith)
        .mapNotNull { it.decidedAt }
        .distinct()

/** The parent's parameter genes, perturbed, and a fresh seed for every draw. */
class Reseed(private val perturb: Double, private val params: () -> Map<String, ParamSpec>) :
    Operator {
  override val name = "reseed"
  override val arity = 1
  override val needs = setOf(OperatorInput.UNPINNED_PARENT)

  override fun apply(parents: List<Individual>, rng: Random): Genome {
    val parent = parents.single()
    require(!parent.pinned) { "reseed takes only parents without pinned draws" }
    val genes =
        params().mapValues { (name, spec) ->
          val value = parent.genome.params[name] ?: spec.default
          val width = spec.range.endInclusive - spec.range.start
          (value + rng.nextGaussian() * perturb * width).coerceIn(spec.range)
        }
    return Genome(params = genes, sources = listOf(DrawSource(Scope.All, rng.nextLong())))
  }
}

/**
 * Redraws [count] draws the parent's run consulted: first at the decisions that fixed its rarest
 * new features or settled parts it missed, then at the [frontierWindow] decisions from each
 * `frontier_step` its evaluators gave, then uniformly; within [focus] (site patterns) if set.
 */
class Reset(
    private val count: Int,
    private val focus: List<Regex>,
    private val frontierWindow: Int = 10,
    private val runsWith: (Attribution) -> Int,
) : Operator {
  override val name = "reset"
  override val arity = 1
  override val needs = setOf(OperatorInput.CONSULTED)

  private fun inFocus(key: DrawKey) =
      focus.isEmpty() || key !is DrawKey.Event || focus.any { it.matches(key.id.site.method) }

  override fun apply(parents: List<Individual>, rng: Random): Genome {
    val parent = parents.single()
    val consulted = parent.run.consulted
    val chosen = LinkedHashSet<DrawKey>()
    for (step in aimed(parent, runsWith)) {
      if (chosen.size >= count) break
      val keys = consulted.getOrNull(step)?.filter(::inFocus) ?: continue
      if (keys.isNotEmpty()) chosen.add(keys[rng.nextInt(keys.size)])
    }
    val near =
        parent.run.values
            .filterKeys { it.endsWith(".frontier_step") }
            .values
            .flatMap { f -> (f.toInt() until f.toInt() + frontierWindow) }
            .flatMap { step -> consulted.getOrNull(step)?.filter(::inFocus) ?: emptyList() }
            .distinct()
            .filter { it !in chosen }
            .toMutableList()
    while (chosen.size < count && near.isNotEmpty()) chosen.add(
        near.removeAt(rng.nextInt(near.size))
    )
    val pool = consulted.flatten().distinct().let { all -> all.filter(::inFocus).ifEmpty { all } }
    require(pool.isNotEmpty()) { "reset needs a parent whose run consulted draws" }
    while (chosen.size < minOf(count, pool.size)) chosen.add(pool[rng.nextInt(pool.size)])
    val base = usedDraws(parent)
    return base.copy(
        draws = base.draws + chosen.associateWith { fresh(rng) },
        pinned = base.pinned - chosen,
    )
  }
}

/**
 * The child takes parent A's draws on one scope and B's elsewhere: one point for `Position` keys; a
 * resource, a thread or a run prefix for `Event` keys. Parameter genes cross uniformly, or come
 * from the parent without pinned draws when the other has them.
 */
class Crossover(private val params: () -> Map<String, ParamSpec>) : Operator {
  override val name = "crossover"
  override val arity = 2
  override val needs = setOf(OperatorInput.TWO_DISTINCT_PARENTS)

  override fun apply(parents: List<Individual>, rng: Random): Genome {
    val (a, b) = parents
    return child(a, b, scope(a, rng), rng)
  }

  private fun scope(a: Individual, rng: Random): Scope {
    val keys = a.run.consulted.flatten()
    val events = keys.filterIsInstance<DrawKey.Event>()
    val positions = keys.filterIsInstance<DrawKey.Position>()
    if (events.isNotEmpty() && events.size >= positions.size) {
      val resources = events.mapNotNull { it.id.resource?.name }.distinct()
      val threads = events.map { it.id.thread.spawnPath }.distinct()
      val kinds =
          listOfNotNull(
              "resource".takeIf { resources.isNotEmpty() },
              "thread".takeIf { threads.size > 1 },
              "prefix".takeIf { a.run.consulted.size > 1 },
          )
      return when (kinds.getOrNull(rng.nextInt(maxOf(kinds.size, 1)))) {
        "resource" -> Scope.Events(resource = resources[rng.nextInt(resources.size)])
        "thread" -> Scope.Events(thread = threads[rng.nextInt(threads.size)])
        "prefix" -> {
          val cut = 1 + rng.nextInt(a.run.consulted.size - 1)
          Scope.EventIds(
              a.run.consulted.take(cut).flatten().filterIsInstance<DrawKey.Event>().mapTo(
                  HashSet()
              ) {
                it.id
              }
          )
        }
        else -> Scope.All
      }
    }
    if (positions.isNotEmpty()) {
      return Scope.Positions(0, 1 + rng.nextInt(maxOf(1, positions.maxOf { it.i })))
    }
    val names = keys.filterIsInstance<DrawKey.Named>().map { it.name }.distinct()
    return if (names.isNotEmpty()) Scope.Named(names[rng.nextInt(names.size)]) else Scope.All
  }

  /**
   * The draws each parent's run used (its consulted and pinned keys) are written out, A's inside
   * [scope] and B's outside it; B's sources supply the rest. A child is thus no larger than its
   * parents' runs, and a key A or B used keeps its value.
   */
  fun child(a: Individual, b: Individual, scope: Scope, rng: Random): Genome {
    fun used(x: Individual) = x.run.consulted.flatten().toSet() + x.genome.pinned
    // A decision whose draws are all in A's scope keeps A's engine draws there (the gate's).
    val claimed = HashSet<DrawKey>()
    for (keys in a.run.consulted) {
      val draws = keys.filter { it !is DrawKey.Named }
      if (draws.isNotEmpty() && draws.all(scope::matches)) {
        claimed.addAll(keys.filterIsInstance<DrawKey.Named>())
      }
    }
    val fromA = used(a).filter { scope.matches(it) || it in claimed }
    val fromB = used(b).filterNot { scope.matches(it) || it in claimed }
    val draws = LinkedHashMap<DrawKey, Double>()
    fromA.forEach { draws[it] = a.genome.draw(it) }
    fromB.forEach { draws[it] = b.genome.draw(it) }
    return Genome(
        params = genes(a.genome, b.genome, rng),
        sources = b.genome.sources,
        draws = draws,
        pinned =
            fromA.filter { it in a.genome.pinned }.toSet() + fromB.filter { it in b.genome.pinned },
    )
  }

  private fun genes(a: Genome, b: Genome, rng: Random): Map<String, Double> {
    return when {
      a.pinned.isNotEmpty() && b.pinned.isEmpty() -> b.params
      b.pinned.isNotEmpty() && a.pinned.isEmpty() -> a.params
      else ->
          (a.params.keys + b.params.keys + params().keys).associateWith {
            (if (rng.nextBoolean()) a.params[it] ?: b.params[it] else b.params[it] ?: a.params[it])
                ?: params().getValue(it).default
          }
    }
  }
}

/** A baseline scheduler's run: [pick] chooses the baseline; the engine decodes it (§1.5). */
class Immigrant(val from: List<String>) : Operator {
  override val name = "immigrant"
  override val arity = 0
  override val needs = setOf(OperatorInput.BASELINES)

  fun pick(rng: Random): String = from[rng.nextInt(from.size)]

  override fun apply(parents: List<Individual>, rng: Random) =
      Genome(sources = listOf(DrawSource(Scope.All, rng.nextLong())))
}

/**
 * §2.3's `swap` for the `keys` interpreter: exchanges the keys of two racing events at one
 * decision, aimed at the decisions that fixed the parent's rarest new features or settled parts it
 * missed.
 */
class Swap(private val keys: Keys) : Operator {
  override val name = "swap"
  override val arity = 1
  override val needs = setOf(OperatorInput.RACES)
  private var context = OperatorContext({ null }, { 0 })

  override fun bind(context: OperatorContext) {
    this.context = context
  }

  override fun apply(parents: List<Individual>, rng: Random): Genome {
    val parent = parents.single()
    val races = parent.run.races
    require(races.isNotEmpty()) { "swap needs a parent with races" }
    val aimedRaces =
        aimed(parent, context.runsWith).firstNotNullOfOrNull { step ->
          races.filter { it.step == step }.ifEmpty { null }
        }
    val pool = aimedRaces ?: races
    val race = pool[rng.nextInt(pool.size)]
    val ranLast = parent.run.decisions.getOrNull(race.step)?.ranLast
    val attempts = parent.run.consulted.flatten().filterIsInstance<DrawKey.Event>()
    fun span(key: DrawKey.Event) =
        (attempts.filter { it.id == key.id }.maxOfOrNull { it.attempt } ?: key.attempt) -
            key.attempt
    return Keys.swap(
        usedDraws(parent),
        race.a,
        race.b,
        maxOf(span(race.a), span(race.b)),
        keys.factor(
            parent.genome,
            race.threadA,
            race.threadA == ranLast,
            context.specOf,
            race.ratingA,
        ),
        keys.factor(
            parent.genome,
            race.threadB,
            race.threadB == ranLast,
            context.specOf,
            race.ratingB,
        ),
    )
  }
}
