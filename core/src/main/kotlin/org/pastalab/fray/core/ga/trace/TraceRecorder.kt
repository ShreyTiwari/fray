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
import org.pastalab.fray.rmi.ScheduleObserver
import org.pastalab.fray.rmi.TestStatusObserver
import org.pastalab.fray.runtime.DeadlockException
import org.pastalab.fray.runtime.LivenessException

class TraceRecorder(private val report: Path, identity: ThreadIdentity) :
    ScheduleObserver<ThreadContext>, TestStatusObserver {
  val listeners = mutableListOf<Consumer<RunTrace>>()
  val threads = ThreadNamer(identity)
  val names = EventNamer(threads)

  private var decisions = ArrayList<Decision>()
  private var events = ArrayList<Event>()
  private var operations = IdentityHashMap<Event, Operation?>()
  private var lastThread: ThreadContext? = null
  private val dumpLimit = Integer.getInteger("fray.ga.dumpTraces", 0)
  private var dumped = 0
  private val json = Json { allowStructuredMapKeys = true }

  override fun onExecutionStart() {
    threads.reset()
    names.reset()
    decisions = ArrayList()
    events = ArrayList()
    operations = IdentityHashMap()
    lastThread = null
  }

  override fun onNewSchedule(
      enabledThreads: List<ThreadContext>,
      allThreads: Collection<ThreadContext>,
      scheduled: ThreadContext,
  ) {
    threads.observe(allThreads)
    var chosenEvent: Event? = null
    if (enabledThreads.size >= 2) {
      val step = decisions.size
      val pending = LinkedHashMap<ThreadId, Event>()
      for (t in enabledThreads) {
        val p = names.pendingOf(t)
        val event = Event(step, p.id)
        operations[event] = p.conflictOp
        pending[threads.threadId(t)] = event
        if (t === scheduled) chosenEvent = event
      }
      val last = lastThread
      val preemptive = last != null && last !== scheduled && enabledThreads.any { it === last }
      decisions.add(Decision(step, pending, threads.threadId(scheduled), preemptive))
    }
    val p = names.pendingOf(scheduled)
    if (!p.executed) {
      p.executed = true
      val event = chosenEvent ?: Event(decisions.size - 1, p.id)
      operations[event] = p.conflictOp
      events.add(event)
    }
    lastThread = scheduled
  }

  override fun onContextSwitch(current: ThreadContext, next: ThreadContext) {}

  override fun onReportError(throwable: Throwable) {}

  override fun onExecutionDone(bugFound: Throwable?) {
    val trace =
        RunTrace(decisions, events, emptyList(), emptyList(), null, outcome(bugFound), operations)
    if (dumped < dumpLimit) {
      dumped++
      (report / "ga").createDirectories()
      (report / "ga" / "traces.jsonl")
          .toFile()
          .appendText(json.encodeToString(RunTrace.serializer(), trace) + "\n")
    }
    listeners.forEach { it.accept(trace) }
  }

  override fun saveToReportFolder(path: Path) {}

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
