package org.pastalab.fray.core.ga.trace

import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.function.Consumer
import kotlin.io.path.createDirectories
import kotlin.io.path.div
import kotlinx.serialization.json.Json
import org.pastalab.fray.core.ThreadContext
import org.pastalab.fray.core.concurrency.operations.Operation
import org.pastalab.fray.core.ga.config.ThreadIdentity
import org.pastalab.fray.core.ga.eval.Need
import org.pastalab.fray.rmi.ScheduleObserver
import org.pastalab.fray.rmi.TestStatusObserver
import org.pastalab.fray.runtime.DeadlockException
import org.pastalab.fray.runtime.FrayProbe
import org.pastalab.fray.runtime.LivenessException
import org.pastalab.fray.runtime.MemoryOpType

class TraceRecorder(
    private val report: Path,
    identity: ThreadIdentity,
    needs: Set<Need>,
    /** A method's rating from the deprioritize skill's file, when one is loaded (§3.1). */
    private val rating: ((String) -> Double)? = null,
) : ScheduleObserver<ThreadContext>, TestStatusObserver, MemoryHook.Sink {
  val listeners = mutableListOf<Consumer<RunTrace>>()
  val threads = ThreadNamer(identity)
  val names = EventNamer(threads, Need.SITES in needs)

  private val recordDecisions = Need.DECISIONS in needs
  private val recordEvents = Need.EVENTS in needs
  private var step = -1
  private val probes =
      if (Need.OBSERVATIONS in needs || Need.RESULT in needs) ProbeSink(threads) { step } else null
  private val watch = probes?.let { Watch(threads, { step }, it::add) }
  private var decisions = ArrayList<Decision>()
  private var events = ArrayList<Event>()
  private var schedule = ArrayList<EventId>()
  private var decisionCalls = ArrayList<Int>()

  /** Where Fray saved this run's recording, if it saved one. */
  var lastRecording: Path? = null
    private set

  private var operations = IdentityHashMap<Event, Operation?>()
  private var lastThread: ThreadContext? = null
  private var reported: ThreadId? = null
  private val dumpLimit = Integer.getInteger("fray.ga.dumpTraces", 0)
  private var dumped = 0
  private val json = Json { allowStructuredMapKeys = true }

  override fun onExecutionStart() {
    threads.reset()
    names.reset()
    step = -1
    decisions = ArrayList()
    events = ArrayList()
    schedule = ArrayList()
    decisionCalls = ArrayList()
    lastRecording = null
    operations = IdentityHashMap()
    lastThread = null
    reported = null
    probes?.reset()
    FrayProbe.sink = probes
  }

  override fun onNewSchedule(
      enabledThreads: List<ThreadContext>,
      allThreads: Collection<ThreadContext>,
      scheduled: ThreadContext,
  ) {
    threads.observe(allThreads)
    watch?.flush()
    val choice = enabledThreads.size >= 2
    if (choice) step++
    if (recordDecisions || recordEvents) {
      var chosenEvent: Event? = null
      if (choice) {
        val pending = LinkedHashMap<ThreadId, Event>()
        for (t in enabledThreads) {
          val p = names.pendingOf(t)
          val event = event(p.id)
          pending[threads.threadId(t)] = event
          if (t === scheduled) chosenEvent = event
          if (recordDecisions) operations[event] = p.conflictOp
        }
        if (recordDecisions) {
          decisionCalls.add(schedule.size)
          val last = lastThread
          val preemptive = last != null && last !== scheduled && enabledThreads.any { it === last }
          decisions.add(Decision(step, pending, threads.threadId(scheduled), preemptive))
        }
      }
      val p = names.pendingOf(scheduled)
      if (recordEvents) schedule.add(p.id)
      if (!p.executed) {
        p.executed = true
        if (recordEvents) {
          val event = chosenEvent ?: event(p.id)
          operations[event] = p.conflictOp
          events.add(event)
        }
      }
    }
    lastThread = scheduled
  }

  private fun event(id: EventId) = Event(step, id, rating?.invoke(id.site.method) ?: 1.0)

  override fun onContextSwitch(current: ThreadContext, next: ThreadContext) {}

  /** Fray reports a bug on the failing thread (in explore mode, only a campaign's first bug). */
  override fun onReportError(throwable: Throwable) {
    reported = threads.eventThread(threads.threadId(Thread.currentThread()))
  }

  override fun onExecutionDone(bugFound: Throwable?) {
    FrayProbe.sink = null
    watch?.flush()
    val trace =
        RunTrace(
            decisions,
            events,
            probes?.allObservations() ?: emptyList(),
            probes?.waypoints ?: emptyList(),
            probes?.result,
            outcome(bugFound),
            operations,
            schedule,
            decisionCalls,
            failing(bugFound),
        )
    if (dumped < dumpLimit) {
      dumped++
      (report / "ga").createDirectories()
      (report / "ga" / "traces.jsonl")
          .toFile()
          .appendText(json.encodeToString(RunTrace.serializer(), trace) + "\n")
    }
    listeners.forEach { it.accept(trace) }
  }

  override fun saveToReportFolder(path: Path) {
    lastRecording = path
  }

  override fun field(obj: Any?, owner: String, name: String, type: MemoryOpType) {
    names.field(obj, owner, name, type)
    if (type == MemoryOpType.MEMORY_WRITE) watch?.write(obj, owner, name)
  }

  override fun atomic(obj: Any, type: MemoryOpType) = names.atomic(obj, type)

  override fun array(obj: Any, index: Int, type: MemoryOpType) = names.array(obj, index, type)

  override fun unsafe(obj: Any, offset: Long, type: MemoryOpType) = names.unsafe(obj, offset, type)

  /**
   * The thread that failed: the one Fray reported the bug on; otherwise, from the innermost frame
   * of the exception's stack out, the last thread with a program event in that frame's method. For
   * a deadlock, the thread of the last program event. Null when none of these applies.
   */
  private fun failing(e: Throwable?): ThreadId? {
    e ?: return null
    reported?.let {
      return it
    }
    val inProgram = events.filter { EventNamer.inProgram(it.id.site.method) }
    if (e is DeadlockException) return inProgram.lastOrNull()?.id?.thread
    for (frame in e.stackTrace) {
      val method = "${frame.className}.${frame.methodName}"
      inProgram
          .lastOrNull { it.id.site.method == method }
          ?.let {
            return it.id.thread
          }
    }
    return null
  }

  private fun outcome(e: Throwable?): Outcome =
      when (e) {
        null -> Outcome.Pass
        is DeadlockException -> Outcome.Deadlock
        is LivenessException -> Outcome.Timeout
        else -> {
          val frame =
              e.stackTrace.firstOrNull { f ->
                (EventNamer.FRAY + EventNamer.LIBRARIES).none { f.className.startsWith(it) }
              }
          Outcome.Bug(
              e.javaClass.name + (frame?.let { " at ${it.className}.${it.methodName}" } ?: "")
          )
        }
      }
}
