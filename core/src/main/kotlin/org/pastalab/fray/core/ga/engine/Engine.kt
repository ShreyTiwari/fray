package org.pastalab.fray.core.ga.engine

import java.nio.file.Path
import java.util.Random
import java.util.SplittableRandom
import kotlin.io.path.div
import kotlin.io.path.readText
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.sqrt
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.pastalab.fray.core.ga.DecisionLog
import org.pastalab.fray.core.ga.GeneticScheduler
import org.pastalab.fray.core.ga.RunDecoder
import org.pastalab.fray.core.ga.config.GaConfig
import org.pastalab.fray.core.ga.config.InterpreterConfig
import org.pastalab.fray.core.ga.config.RatingsUse
import org.pastalab.fray.core.ga.config.Role
import org.pastalab.fray.core.ga.eval.Attribution
import org.pastalab.fray.core.ga.eval.Campaign
import org.pastalab.fray.core.ga.eval.Constraints
import org.pastalab.fray.core.ga.eval.Diagnostics
import org.pastalab.fray.core.ga.eval.RunFeedback
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Draws
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.interp.Interpreter
import org.pastalab.fray.core.ga.interp.ParamSpec
import org.pastalab.fray.core.ga.interp.PctInterpreter
import org.pastalab.fray.core.ga.interp.buildInterpreter
import org.pastalab.fray.core.ga.interp.effectiveParams
import org.pastalab.fray.core.ga.interp.glob
import org.pastalab.fray.core.ga.island.Migrant
import org.pastalab.fray.core.ga.island.Sync
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.EventNamer
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.TraceRecorder
import org.pastalab.fray.core.logger.FrayLogger

/** A run the engine decided on: the genome, the interpreter that decodes it, and its origin. */
class Planned(
    val genome: Genome,
    val interpreter: Interpreter,
    val interpreterConfig: InterpreterConfig,
    val specOf: (String) -> ParamSpec?,
    /** The operator that made the genome; null for random genomes, seeds, checks and replays. */
    val operator: String?,
    val parents: List<Individual>,
    /** How ratings act on this run: never on a baseline immigrant. */
    val ratingUse: RatingsUse = RatingsUse.OFF,
) {
  var runId = -1L
}

/**
 * What happens between runs (§1.1): generation 1 is the seeding imports, then baseline runs and
 * random genomes in turn; from generation 2, each run is a child of the population, made by an
 * operator chosen by adaptive pursuit. After each generation the population is rescored.
 */
class Engine(
    private val config: GaConfig,
    val interpreter: Interpreter,
    internal val recorder: TraceRecorder,
    val campaign: Campaign,
    private val diagnostics: Diagnostics?,
    report: Path?,
    private val logger: FrayLogger?,
    val ratings: Ratings? = null,
    /** This island's link to the others (§1.6), when the campaign has several. */
    val sync: Sync? = null,
) {
  private val s = config.scheduler

  init {
    require(ratings == null || s.ratings.use != RatingsUse.INTERPRETER || interpreter.usesRatings) {
      "scheduler.ratings.use: interpreter, but ${interpreter.name} does not apply ratings; " +
          "use gate or auto"
    }
  }

  /**
   * How ratings act on runs of [i] (§2.5): `auto` is `interpreter` if [i] applies them, else
   * `gate`.
   */
  private fun ratingUseFor(i: Interpreter): RatingsUse =
      when {
        ratings == null -> RatingsUse.OFF
        s.ratings.use == RatingsUse.AUTO ->
            if (i.usesRatings) RatingsUse.INTERPRETER else RatingsUse.GATE
        s.ratings.use == RatingsUse.INTERPRETER && !i.usesRatings -> RatingsUse.GATE
        else -> s.ratings.use
      }

  /** Ratings act on the island's runs, seeds and replays; a baseline immigrant stays a baseline. */
  internal fun ratingUse(plan: Planned): RatingsUse = plan.ratingUse

  private val choicePoints = HashMap<String, Long>()
  private val featuresFixed = HashMap<String, Long>()
  private var decisionsSeen = 0L
  private val rng = Random(s.seed)
  private val generationSize = s.population.generation
  private val warmup = s.determinism.warmupRuns
  private val overrides = s.interpreter.params
  private var declared = -1
  private var cached = emptyMap<String, ParamSpec>()

  /** The interpreter's parameter genes with overrides; `keys` adds genes as it meets threads. */
  val params: Map<String, ParamSpec>
    get() {
      val specs = interpreter.params
      if (specs.size != declared) {
        cached = effectiveParams(specs, overrides)
        declared = specs.size
      }
      return cached
    }

  internal val epsilon = s.epsilon
  val population = Population(s.population.size, s.niches.max!!)
  val hallOfFame = HallOfFame(report?.let { it / "ga" / "hall_of_fame" })

  /** The runs of the last generation the engine planned, newest last. */
  val history = ArrayDeque<Planned>()

  private val runsWith: (Attribution) -> Int = { campaign.view(it.evaluator).runsWith(it.feature) }
  private val immigrant = Immigrant(s.operators.immigrant.from)
  private val shares =
      mapOf(
          "reseed" to s.operators.reseed.share,
          "reset" to s.operators.reset.share,
          "crossover" to s.operators.crossover.share,
          "swap" to s.operators.swap.share,
          "immigrant" to s.operators.immigrant.share,
          "eda" to s.operators.eda.share,
      )

  /** The operators that are on: an operator whose configured share is 0 is off. */
  private val operators: List<Operator> =
      (listOf(
              Reseed(s.operators.reseed.perturb) { params },
              Reset(
                  s.operators.reset.count,
                  s.focus.sites.map(::glob),
                  s.operators.reset.frontierWindow,
                  runsWith,
              ),
              Crossover { params },
              immigrant,
              Eda(s.operators.eda.topFraction) { params },
          ) + interpreter.operators.onEach { it.bind(OperatorContext({ params[it] }, runsWith)) })
          .filter { (shares[it.name] ?: s.operators.floor) > 0 }
  private val credit =
      OperatorCredit(
          operators.associate { it.name to (shares[it.name] ?: s.operators.floor) },
          s.operators.floor,
          s.operators.pursuit.alpha,
          s.operators.pursuit.beta,
      )
  private val locality = HashMap<String, Pair<Double, Int>>()
  private val objectives = config.evaluators.filter { it.role == Role.OBJECTIVE }
  private val adapters = HashMap<String, Interpreter>()
  private val seeds = s.seeding.imports.map { readEntry(it, "scheduler.seeding.import") }
  private val replay = s.replay?.let { readEntry(it, "scheduler.replay") }
  private val replayInterpreter = replay?.let { interpreterFor(it.interpreter) }
  private val checkIndex = (seeds.size + warmup).toLong()
  private var checked: List<DecisionLog>? = null

  /** Built once: genes an interpreter adds between the two check runs must not change it. */
  private val checkGenome by lazy { randomGenome(checkIndex.toInt()) }
  private var planned = 0L
  private var finished = 0L
  private var generation = 0
  private val start = System.nanoTime()
  private val quantiles = HashMap<String, DoubleArray>()

  /** Children added since the last sync. */
  private val sinceSync = ArrayList<Individual>()

  /** Runs that entered front 1 or added a feature to the campaign: the island's credit. */
  private var credited = 0L
  private val seenNiches = HashSet<Int>()
  private var newNiches = 0

  var interpreterErrors = 0
    private set

  /** Errors in the engine itself (an operator, an evaluator), caught so they never reach Fray. */
  var engineErrors = 0
    private set

  /** `pending`, `passed` or `failed`; `off` when replaying a genome. */
  var determinism = if (replay != null) "off" else "pending"
    private set

  /** For a genome with pinned draws, the share of its pinned program events the last run met. */
  var importFound: Double? = null
    private set

  /** The last run that finished. */
  var lastRun: RunDecoder? = null
    private set

  /** The run being decoded: after the last run, Fray prepares one more that never runs. */
  var current: RunDecoder? = null
    private set

  /** A genome file, or a hall-of-fame entry with its interpreter. */
  private fun readEntry(path: String, key: String): HallEntry {
    val text = Path.of(path).readText()
    val json = HallOfFame.JSON.parseToJsonElement(text).jsonObject
    val entry =
        if ("genome" in json) HallOfFame.JSON.decodeFromJsonElement(HallEntry.serializer(), json)
        else HallEntry("", -1, 0.0, s.interpreter, Genome.fromJson(text))
    require(entry.genome.sources.any { it.scope == Scope.All }) {
      "$key: $path: the genome needs a draw source with scope `all`, so that every draw has a value"
    }
    return entry
  }

  private fun interpreterFor(c: InterpreterConfig): Interpreter =
      if (c == s.interpreter) interpreter else buildInterpreter(config, c)

  private fun specsOf(i: Interpreter): (String) -> ParamSpec? =
      if (i === interpreter) { name -> params[name] } else i.params.associateBy { it.name }::get

  // --- Planning ---------------------------------------------------------------------------------

  /** The next run: a genome and the interpreter to decode it with. */
  fun plan(): Planned {
    val index = planned++
    val plan =
        when {
          replay != null -> entryRun(replay, replayInterpreter!!)
          index < seeds.size ->
              seeds[index.toInt()].let { entryRun(it, interpreterFor(it.interpreter)) }
          index == checkIndex || index == checkIndex + 1 -> main(checkGenome, null, emptyList())
          index < generationSize ->
              if (index % 2 == 1L && immigrant.from.isNotEmpty()) immigrantRun(null)
              else random(index)
          else -> breed(index)
        }
    history.addLast(plan)
    if (history.size > generationSize) history.removeFirst()
    return plan
  }

  private fun main(genome: Genome, operator: String?, parents: List<Individual>) =
      Planned(
          genome,
          interpreter,
          s.interpreter,
          specsOf(interpreter),
          operator,
          parents,
          ratingUseFor(interpreter),
      )

  private fun entryRun(entry: HallEntry, i: Interpreter) =
      Planned(entry.genome, i, entry.interpreter, specsOf(i), null, emptyList(), ratingUseFor(i))

  private fun random(index: Long) = main(randomGenome(index.toInt()), null, emptyList())

  /**
   * A genome with random parameter genes and one seed, a function of the config's seed and [index].
   */
  fun randomGenome(index: Int): Genome {
    val r = SplittableRandom(Draws.mix(s.seed, index.toLong()))
    val seed = r.nextLong()
    return Genome(
        params =
            params.mapValues { (_, p) ->
              p.range.start + r.nextDouble() * (p.range.endInclusive - p.range.start)
            },
        sources = listOf(DrawSource(Scope.All, seed)),
    )
  }

  /** A baseline's run; [operator] is null in generation 1, where it seeds rather than breeds. */
  private fun immigrantRun(operator: String?): Planned {
    val source = immigrant.pick(rng)
    val depth = Regex("pct(\\d+)").matchEntire(source)?.groupValues?.get(1)?.toDouble()
    val c = InterpreterConfig(name = source)
    val adapter = adapters.getOrPut(source) { buildInterpreter(config, c) }
    val genome =
        immigrant.apply(emptyList(), rng).let { g ->
          depth?.let { g.copy(params = mapOf("depth" to it)) } ?: g
        }
    return Planned(genome, adapter, c, specsOf(adapter), operator, emptyList())
  }

  /** Whether [x] is in a niche this island owns: parents come only from those (§1.6). */
  private fun owned(x: Individual) = sync?.owns(x.nicheHash) ?: true

  private fun eligible(op: Operator): (Individual) -> Boolean {
    val can: (Individual) -> Boolean =
        when (op.name) {
          "reseed" -> { x -> !x.pinned }
          "reset" -> { x -> x.run.consulted.any { it.isNotEmpty() } }
          "swap" -> { x -> x.run.races.isNotEmpty() }
          else -> { _ -> true }
        }
    return { x -> owned(x) && can(x) }
  }

  /** The probability of choosing each operator that can act now. */
  fun operatorProbabilities(): Map<String, Double> = credit.probabilities(enabledOperators())

  /** The operators whose needs the population and config can meet now. */
  fun enabledOperators(): Set<String> =
      operators
          .filter { op ->
            op.needs.all { need ->
              when (need) {
                OperatorInput.BASELINES -> immigrant.from.isNotEmpty()
                OperatorInput.TWO_DISTINCT_PARENTS -> population.members.count(::owned) >= 2
                else -> population.members.any(eligible(op))
              }
            }
          }
          .mapTo(LinkedHashSet()) { it.name }

  private fun breed(index: Long): Planned {
    val enabled = enabledOperators()
    if (enabled.isEmpty()) return random(index)
    var u = rng.nextDouble()
    var name = enabled.last()
    for ((op, p) in credit.probabilities(enabled)) {
      u -= p
      if (u < 0) {
        name = op
        break
      }
    }
    val op = operators.first { it.name == name }
    if (op === immigrant) return immigrantRun(immigrant.name)
    if (op.arity == 0) return main(op.apply(emptyList(), rng), op.name, emptyList())
    val a = population.tournament(rng, eligible(op)) ?: return random(index)
    val parents =
        if (op.arity < 2) listOf(a)
        else
            listOf(
                a,
                population.tournament(rng) { owned(it) && it !== a && it.genome != a.genome }
                    ?: return random(index),
            )
    return main(op.apply(parents, rng), op.name, parents)
  }

  // --- Fray hooks -------------------------------------------------------------------------------

  fun nextRun(): GeneticScheduler {
    val plan =
        try {
          plan()
        } catch (e: Throwable) {
          engineError(e)
          main(randomGenome(planned.toInt()), null, emptyList())
        }
    val run = RunDecoder(this, plan, planned - 1)
    current = run
    try {
      plan.interpreter.begin(run.reader)
    } catch (e: Throwable) {
      interpreterError(e, run)
    }
    return GeneticScheduler(run.runtimeRandom, run)
  }

  fun runDone(trace: RunTrace) {
    try {
      done(trace)
    } catch (e: Throwable) {
      engineError(e)
    }
  }

  private fun done(trace: RunTrace) {
    val run = current ?: return
    lastRun = run
    // Events at JDK or Kotlin sites ran with no program frame on the stack (thread teardown, class
    // loading); whether they recur depends on JVM-wide state, so they do not count.
    val pinned =
        run.genome.pinned.mapNotNullTo(HashSet()) { key ->
          (key as? DrawKey.Event)?.id?.takeIf { id ->
            EventNamer.LIBRARIES.none { id.site.method.startsWith(it) }
          }
        }
    if (pinned.isNotEmpty()) {
      val seen = trace.events.mapTo(HashSet()) { it.id }
      importFound = pinned.count { it in seen }.toDouble() / pinned.size
    }
    checkDeterminism(run)
    if (replay != null) {
      campaign.add(trace)
    } else {
      finish(run.planned, trace, System.nanoTime() - run.started, run)
    }
  }

  private fun checkDeterminism(run: RunDecoder) {
    if (determinism != "pending") return
    if (run.index == checkIndex) {
      checked = run.decisions
    } else if (run.index == checkIndex + 1) {
      determinism = if (run.decisions == checked) "passed" else "failed"
      if (determinism == "failed") {
        logger?.info(
            "GA determinism check failed: runs $checkIndex and ${checkIndex + 1} decoded the " +
                "same genome and made different decisions"
        )
      }
    }
  }

  private fun engineError(e: Throwable) {
    if (engineErrors++ == 0)
        logger?.info("GA engine error, run continues: ${e.stackTraceToString()}")
  }

  internal fun interpreterError(e: Throwable, run: RunDecoder) {
    if (interpreterErrors++ == 0) {
      logger?.info(
          "GA interpreter ${run.planned.interpreter.name} threw in run ${run.index}: " +
              e.stackTraceToString()
      )
    }
  }

  // --- After a run ------------------------------------------------------------------------------

  /** Scores a finished run, keeps its bug, adds it to the population, and credits its operator. */
  fun finish(plan: Planned, trace: RunTrace, wallNanos: Long, decoder: RunDecoder? = null) {
    try {
      score(plan, trace, wallNanos, decoder)
    } finally {
      if (++finished % generationSize == 0L) endGeneration()
      if (sync != null && finished % s.migrateEveryRuns == 0L) synchronize(sync)
    }
  }

  /**
   * §1.6: counts become campaign-wide; children added since the last sync that landed in a niche
   * another island of the group owns move to it, with their runs; those sent here join.
   */
  private fun synchronize(sync: Sync) {
    // Migrants first: their senders published counts before sending them, so the counts read
    // next include their runs.
    val arrived = sync.take()
    sync.shareCounts(campaign)
    sync.refresh()
    val members = population.members.toHashSet()
    val leaving = ArrayList<Individual>()
    try {
      for (x in sinceSync) {
        if (x !in members || sync.owns(x.nicheHash)) continue
        sync.send(Migrant(x.genome, x.run, campaign.extractsOf(x.runId)), sync.ownerOf(x.nicheHash))
        leaving.add(x)
      }
    } finally {
      // What was sent leaves, even if a later send failed; nothing is sent twice.
      if (leaving.isNotEmpty()) population.removeAll(leaving)
      leaving.forEach { campaign.forget(it.runId) }
      sinceSync.clear()
    }
    arrived.forEach(::adopt)
  }

  /** A migrant joins under this island's objectives, scored against its campaign. */
  private fun adopt(m: Migrant) {
    val id = campaign.adopt(m.extracts)
    val child =
        Individual(id, m.genome, objectivesOf(campaign.rescore(listOf(id)).getValue(id)), m.record)
    val descriptor = descriptor(child)
    child.nicheHash = Sync.ownership(descriptor, s.niches.by!!)
    population.add(child, descriptor).forEach { campaign.forget(it.runId) }
    if (seenNiches.add(child.niche)) newNiches++
    if (child !in population.members) campaign.forget(id)
    // One whose niche this island no longer owns (its owner finished) moves on at the next sync.
    else if (!owned(child)) sinceSync.add(child)
  }

  /** At the end of the campaign: the last counts, and this island's state for the launcher. */
  fun closeIsland() {
    val sync = sync ?: return
    // A failure here must not stop the state from being written: without it the island counts as
    // dead.
    val best =
        try {
          sync.shareCounts(campaign)
          population.best(1).firstOrNull()?.also {
            sync.writeOwn(
                "sample.json",
                HallOfFame.JSON.encodeToString(
                    HallEntry.serializer(),
                    HallEntry("", it.runId, 0.0, s.interpreter, it.genome),
                ),
            )
          }
        } catch (e: Exception) {
          engineError(e)
          null
        }
    val state = buildJsonObject {
      put("index", sync.index)
      putJsonArray("group") { sync.group.forEach { add(JsonPrimitive(it)) } }
      put("runs", finished)
      put("wall_s", (System.nanoTime() - start) / 1e9)
      put("credited", credited)
      put("sent", sync.sent)
      putJsonObject("sent_to") { sync.sentTo.forEach { (to, n) -> put(to.toString(), n) } }
      put("taken", sync.taken)
      putJsonArray("hb_class") {
        config.evaluators.filter { it.kind == "hb_class" }.forEach { add(JsonPrimitive(it.name)) }
      }
      best?.let { put("sample_result", it.run.result) }
      putJsonArray("hall_of_fame") {
        for (e in hallOfFame.entries.values) {
          addJsonObject {
            put("signature", e.signature)
            put("run", e.run)
            put("wall_s", e.wallS)
          }
        }
      }
    }
    sync.writeOwn("state.json", state.toString())
  }

  private fun score(plan: Planned, trace: RunTrace, wallNanos: Long, decoder: RunDecoder?) {
    val before = campaign.evaluators.keys.sumOf { campaign.features(it) }
    val feedback =
        try {
          campaign.add(trace, keep = true)
        } catch (e: Throwable) {
          campaign.forget(campaign.runs - 1)
          throw e
        }
    plan.runId = feedback.runId
    val added = campaign.evaluators.keys.sumOf { campaign.features(it) } > before
    ratings?.let { countRatings(it, trace, feedback) }
    val imported =
        if (plan.interpreter === interpreter) null
        else interpreter.importRun(trace)?.withRuntimeOf(plan.genome)
    signature(trace.outcome)
        ?.takeIf { it !in hallOfFame.entries }
        ?.let { signature ->
          val fc = s.failureConstraints
          // An imported run replays under the main interpreter; a baseline such as SURW keeps state
          // across runs that its genome does not hold.
          hallOfFame.record(
              HallEntry(
                  signature,
                  feedback.runId,
                  (System.nanoTime() - start) / 1e9,
                  if (imported != null) s.interpreter else withState(plan),
                  imported ?: plan.genome,
                  recorder.lastRecording?.toString(),
                  Constraints.fromFailure(trace, fc.lastEvents, fc.max),
              )
          )
        }
    val genome = if (plan.interpreter === interpreter) plan.genome else imported
    var entered = false
    if (genome != null) {
      val main = decoder.takeIf { plan.interpreter === interpreter }
      val child =
          Individual(
              feedback.runId,
              genome,
              objectivesOf(feedback.scores),
              record(trace, feedback, genome, main, plan.ratingUse == RatingsUse.INTERPRETER),
          )
      plan.operator?.let { recordLocality(it, child, plan.parents) }
      val descriptor = descriptor(child)
      child.nicheHash = Sync.ownership(descriptor, s.niches.by!!)
      val removed = population.add(child, descriptor)
      sinceSync.add(child)
      if (seenNiches.add(child.niche)) newNiches++
      removed.forEach { campaign.forget(it.runId) }
      entered = child in population.members && child.rank == 0
    } else {
      campaign.forget(feedback.runId)
    }
    if (entered || added) credited++
    plan.operator?.let { op ->
      val reward = (if (entered || added) 1.0 else 0.0) / maxOf(wallNanos / 1e9, MIN_SECONDS)
      credit.reward(op, reward, enabledOperators())
    }
  }

  /** For the ratings check (§4.3): listed methods' choice points, and new features they fixed. */
  private fun countRatings(r: Ratings, trace: RunTrace, feedback: RunFeedback) {
    fun listedAt(step: Int) =
        trace.decisions
            .getOrNull(step)
            ?.pending
            ?.values
            ?.mapTo(HashSet()) { it.id.site.method }
            ?.filter { it in r.confidence } ?: emptyList()
    decisionsSeen += trace.decisions.size
    for (d in trace.decisions.indices) listedAt(d).forEach {
      choicePoints.merge(it, 1L, Long::plus)
    }
    for (a in feedback.newFeatures) {
      a.decidedAt?.let { step ->
        listedAt(step).forEach { featuresFixed.merge(it, 1L, Long::plus) }
      }
    }
  }

  private fun signature(outcome: Outcome): String? =
      when (outcome) {
        is Outcome.Bug -> outcome.signature
        Outcome.Deadlock -> "Deadlock"
        Outcome.Timeout -> "Timeout"
        Outcome.Pass -> null
      }

  private fun withState(plan: Planned): InterpreterConfig {
    val step = (plan.interpreter as? PctInterpreter)?.maxStep ?: return plan.interpreterConfig
    return plan.interpreterConfig.copy(
        settings = JsonObject(plan.interpreterConfig.settings + ("max_step" to JsonPrimitive(step)))
    )
  }

  private fun objectivesOf(scores: Map<String, Double>): DoubleArray =
      objectives
          .map { e ->
            scores["${e.name}.${e.score}"]
                ?: scores.entries.firstOrNull { it.key.startsWith("${e.name}.") }?.value
                ?: 0.0
          }
          .toDoubleArray()

  /** What operators need from a run: keys consulted, decisions, races, new features. */
  private fun record(
      trace: RunTrace,
      feedback: RunFeedback,
      genome: Genome,
      decoder: RunDecoder?,
      rated: Boolean,
  ): RunRecord {
    val consulted = decoder?.consulted ?: importedConsulted(trace, genome)
    val decisions = decoder?.decisions ?: importedDecisions(trace)
    val races =
        if (operators.any { OperatorInput.RACES in it.needs }) {
          races(
              trace,
              consulted,
              (feedback.newFeatures + feedback.missed).mapNotNullTo(HashSet()) { it.decidedAt },
              rated,
          )
        } else {
          emptyList()
        }
    return RunRecord(
        consulted,
        decisions,
        races,
        feedback.newFeatures,
        feedback.missed,
        trace.outcome,
        feedback.values,
        trace.result?.toString(),
    )
  }

  /**
   * For an imported run, the keys `keys` consults at each decision: each pending event's attempt.
   */
  private fun importedConsulted(trace: RunTrace, genome: Genome): List<List<DrawKey>> {
    if (genome.pinned.isEmpty()) return emptyList()
    val seen = HashMap<EventId, Int>()
    var g = 0
    return trace.decisions.mapIndexed { d, decision ->
      val call = trace.decisionCalls.getOrElse(d) { g }
      while (g < call && g < trace.schedule.size) seen.merge(trace.schedule[g++], 1, Int::plus)
      decision.pending.values.map { DrawKey.Event(it.id, seen[it.id] ?: 0) }
    }
  }

  private fun importedDecisions(trace: RunTrace): List<DecisionLog> =
      trace.decisions.mapIndexed { d, decision ->
        val call = trace.decisionCalls.getOrNull(d)
        val last = call?.takeIf { it > 0 }?.let { trace.schedule.getOrNull(it - 1)?.thread }
        DecisionLog(decision.pending.keys.toList(), decision.chosen, last)
      }

  /**
   * Pairs of pending events that race: all of those at decisions that fixed a new feature or
   * settled a missed part, where `swap` aims, and at most `swap.races_kept` others, sampled
   * uniformly.
   */
  private fun races(
      trace: RunTrace,
      consulted: List<List<DrawKey>>,
      aimed: Set<Int>,
      rated: Boolean,
  ): List<Race> {
    val kept = ArrayList<Race>()
    val atAims = ArrayList<Race>()
    var seen = 0
    val cap = s.operators.swap.racesKept
    trace.decisions.forEachIndexed { d, decision ->
      val keys =
          consulted.getOrNull(d)?.filterIsInstance<DrawKey.Event>()?.associateBy { it.id }
              ?: return@forEachIndexed
      val pending = decision.pending.entries.filter { it.value.id.op != Op.YIELD }
      for (i in pending.indices) {
        for (j in i + 1 until pending.size) {
          val (ta, a) = pending[i]
          val (tb, b) = pending[j]
          if (!trace.conflicts(a, b) && !trace.conflicts(b, a)) continue
          val ka = keys[a.id] ?: continue
          val kb = keys[b.id] ?: continue
          // The ratings the interpreter saw, so that swap's exchanged keys match its keys.
          val race =
              Race(d, ka, ta, kb, tb, if (rated) a.rating else 1.0, if (rated) b.rating else 1.0)
          if (d in aimed) {
            atAims.add(race)
            continue
          }
          seen++
          if (kept.size < cap) kept.add(race)
          else rng.nextInt(seen).let { if (it < cap) kept[it] = race }
        }
      }
    }
    return atAims + kept
  }

  /**
   * §1.4's niche descriptors: `outcome`, `minhash(<evaluator>)`, `<evaluator>.<value>:<bucket>`.
   */
  private fun descriptor(x: Individual): List<Any?> =
      s.niches.by!!.map { d ->
        when {
          d == "outcome" -> x.run.outcome.toString()
          d.startsWith("minhash(") ->
              campaign.minhash(x.runId, d.removePrefix("minhash(").removeSuffix(")"))
          else -> {
            val parts = d.split(":", limit = 2)
            bucket(parts[0], x.run.values[parts[0]], parts.getOrElse(1) { "exact" })
          }
        }
      }

  private fun bucket(name: String, v: Double?, bucketing: String): Any? {
    v ?: return null
    return when {
      bucketing == "exact" -> v
      bucketing == "log2" -> (if (v < 0) -1 else 1) * floor(ln(abs(v) + 1) / ln(2.0)).toInt()
      bucketing.startsWith("width(") ->
          floor(v / bucketing.removePrefix("width(").removeSuffix(")").toDouble()).toLong()
      bucketing.startsWith("quantiles(") -> quantiles[name]?.count { v > it } ?: 0
      else -> throw IllegalArgumentException("scheduler.niches: unknown bucketing '$bucketing'")
    }
  }

  private fun recordLocality(op: String, child: Individual, parents: List<Individual>) {
    if (parents.isEmpty()) return
    val mine = campaign.featureSet(child.runId)
    val similarity =
        parents
            .map { p ->
              val theirs = campaign.featureSet(p.runId)
              val union = (mine + theirs).size
              if (union == 0) 1.0 else mine.count { it in theirs }.toDouble() / union
            }
            .average()
    val (sum, n) = locality[op] ?: (0.0 to 0)
    locality[op] = (sum + similarity) to (n + 1)
  }

  /** Rescores the population, rebuckets quantile niches, ranks, and writes the diagnostics. */
  private fun endGeneration() {
    generation++
    val rescored = campaign.rescore(population.members.map { it.runId })
    population.members.forEach { it.objectives = objectivesOf(rescored[it.runId] ?: emptyMap()) }
    for (d in s.niches.by!!) {
      val match = Regex("(.+):quantiles\\((\\d+)\\)").matchEntire(d) ?: continue
      val (name, k) = match.destructured
      val values = population.members.mapNotNull { it.run.values[name] }.sorted()
      if (values.isEmpty()) continue
      quantiles[name] = DoubleArray(k.toInt() - 1) { values[(it + 1) * values.size / k.toInt()] }
    }
    if (quantiles.isNotEmpty()) {
      population.members.forEach { it.niche = population.nicheOf(descriptor(it)) }
    }
    population.rank()
    operators.filterIsInstance<Eda>().forEach { it.refit(population) }
  }

  fun diagnostics(o: JsonObjectBuilder) {
    o.put("generation", generation)
    o.putJsonObject("engine") {
      put("interpreter", interpreter.name)
      put("interpreter_errors", interpreterErrors)
      put("engine_errors", engineErrors)
      put("determinism", determinism)
      importFound?.let { put("import_found", it) }
    }
    sync?.let { sync ->
      o.putJsonObject("island") {
        put("index", sync.index)
        putJsonArray("group") { sync.group.forEach { add(JsonPrimitive(it)) } }
        put("credited", credited)
        put("sent", sync.sent)
        put("taken", sync.taken)
      }
    }
    ratings?.let { r ->
      o.putJsonObject("ratings") {
        for ((method, c) in r.confidence) {
          putJsonObject(method) {
            put("confidence", c)
            put(
                "choice_share",
                if (decisionsSeen > 0) (choicePoints[method] ?: 0).toDouble() / decisionsSeen
                else 0.0,
            )
            put("features_fixed", featuresFixed[method] ?: 0)
          }
        }
      }
    }
    if (replay != null) return
    val members = population.members
    o.putJsonObject("fronts") {
      put("count", (members.maxOfOrNull { it.rank } ?: -1) + 1)
      put("front1", members.count { it.rank == 0 })
    }
    o.putJsonObject("niches") {
      put("count", population.niches)
      put("new", newNiches)
    }
    newNiches = 0
    val probabilities = credit.probabilities(enabledOperators())
    o.putJsonObject("operators") {
      for (op in operators) {
        putJsonObject(op.name) {
          put("prob", probabilities[op.name] ?: 0.0)
          put("credit_per_s", credit.quality(op.name))
          locality[op.name]?.let { (sum, n) -> put("locality", sum / n) }
        }
      }
    }
    val free =
        members
            .filter { !it.pinned }
            .sortedWith(compareBy<Individual> { it.rank }.thenByDescending { it.crowding })
    if (free.isNotEmpty()) {
      val n = maxOf(1, (free.size * config.diagnostics.topFraction).toInt())
      o.putJsonObject("params") {
        for ((name, spec) in params) {
          val all = free.map { it.genome.params[name] ?: spec.default }
          val mean = all.average()
          val spread = sqrt(all.sumOf { (it - mean) * (it - mean) } / all.size)
          val best = all.take(n).average()
          val rest = all.drop(n).ifEmpty { listOf(best) }.average()
          putJsonObject(name) {
            put("mean", mean)
            put("spread", spread)
            put("top_vs_rest", if (spread > 0) (best - rest) / spread else 0.0)
          }
        }
      }
    }
    o.putJsonArray("hall_of_fame") {
      for (e in hallOfFame.entries.values) {
        addJsonObject {
          put("signature", e.signature)
          put("run", e.run)
          put("wall_s", e.wallS)
        }
      }
    }
  }

  private companion object {
    const val MIN_SECONDS = 1e-6
  }
}
