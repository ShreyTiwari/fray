package org.pastalab.fray.core.ga.engine

import java.util.Random
import kotlinx.serialization.Serializable
import org.pastalab.fray.core.ga.DecisionLog
import org.pastalab.fray.core.ga.eval.Attribution
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.ThreadId

/** Two events pending at one decision that race, with the draw keys consulted for them there. */
@Serializable
data class Race(
    val step: Int,
    val a: DrawKey.Event,
    val threadA: ThreadId,
    val b: DrawKey.Event,
    val threadB: ThreadId,
    /** The ratings the interpreter saw for the two events (1 unless it applies ratings). */
    val ratingA: Double = 1.0,
    val ratingB: Double = 1.0,
)

/** What operators need from an individual's run. */
@Serializable
class RunRecord(
    /** The draw keys consulted at each decision. */
    val consulted: List<List<DrawKey>> = emptyList(),
    val decisions: List<DecisionLog> = emptyList(),
    val races: List<Race> = emptyList(),
    /** New features the run added, with the decision that fixed each, when one did. */
    val attributions: List<Attribution> = emptyList(),
    /** Directed parts the run missed, with the decision that settled each against it. */
    val missed: List<Attribution> = emptyList(),
    val outcome: Outcome = Outcome.Pass,
    val values: Map<String, Double> = emptyMap(),
    /** The run's result as text, so that no program object (or its class loader) is kept. */
    val result: String? = null,
)

/** A genome with its objective vector and niche (§1.1). */
class Individual(
    val runId: Long,
    val genome: Genome,
    var objectives: DoubleArray,
    val run: RunRecord = RunRecord(),
) {
  var niche = 0

  /** The hash that decides which island owns the niche, the same on every island (§1.6). */
  var nicheHash = 0
  var rank = 0
  var crowding = 0.0
  val pinned: Boolean
    get() = genome.pinned.isNotEmpty()
}

/** The individuals kept to breed from, grouped into niches (§1.4). */
class Population(val capacity: Int, val nicheCap: Int) {
  private val list = ArrayList<Individual>()
  private val nicheIds = HashMap<List<Any?>, Int>()

  val members: List<Individual>
    get() = list

  /** Distinct descriptor tuples get their own niche until the cap; beyond it they are hashed. */
  fun nicheOf(descriptor: List<Any?>): Int =
      nicheIds[descriptor]
          ?: if (nicheIds.size < nicheCap) nicheIds.size.also { nicheIds[descriptor] = it }
          else Math.floorMod(descriptor.hashCode(), nicheCap)

  val niches: Int
    get() = list.mapTo(HashSet()) { it.niche }.size

  /**
   * Adds [individual] in the niche of [descriptor]; beyond the capacity, removes the individual
   * with the smallest crowding distance on the worst front that is not the last of its niche.
   */
  fun add(individual: Individual, descriptor: List<Any?>): List<Individual> {
    individual.niche = nicheOf(descriptor)
    list.add(individual)
    rank()
    val removed = ArrayList<Individual>()
    while (list.size > capacity) {
      val sizes = list.groupingBy { it.niche }.eachCount()
      val victim =
          list
              .filter { sizes.getValue(it.niche) > 1 }
              .sortedWith(compareByDescending<Individual> { it.rank }.thenBy { it.crowding })
              .firstOrNull()
              ?: list
                  .sortedWith(compareByDescending<Individual> { it.rank }.thenBy { it.crowding })
                  .first()
      list.remove(victim)
      removed.add(victim)
    }
    if (removed.isNotEmpty()) rank()
    return removed
  }

  fun remove(individual: Individual) = removeAll(listOf(individual))

  fun removeAll(individuals: Collection<Individual>) {
    list.removeAll(individuals.toSet())
    rank()
  }

  /** Recomputes each member's front and crowding distance. */
  fun rank() {
    val ranking = Pareto.rank(list.map { it.objectives })
    list.forEachIndexed { i, x ->
      x.rank = ranking.rank[i]
      x.crowding = ranking.crowding[i]
    }
  }

  /** A niche chosen uniformly among those with an eligible member, then a member of it. */
  fun candidate(rng: Random, eligible: (Individual) -> Boolean): Individual? {
    val byNiche = list.filter(eligible).groupBy { it.niche }
    if (byNiche.isEmpty()) return null
    val niche = byNiche.values.elementAt(rng.nextInt(byNiche.size))
    return niche[rng.nextInt(niche.size)]
  }

  /** A binary tournament under the crowded comparison. */
  fun tournament(rng: Random, eligible: (Individual) -> Boolean): Individual? {
    val x = candidate(rng, eligible) ?: return null
    val y = candidate(rng, eligible) ?: return x
    return if (y.rank < x.rank || (y.rank == x.rank && y.crowding > x.crowding)) y else x
  }

  /** The [n] best members, by front, then crowding distance. */
  fun best(n: Int): List<Individual> =
      list.sortedWith(compareBy<Individual> { it.rank }.thenByDescending { it.crowding }).take(n)
}
