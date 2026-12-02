package org.pastalab.fray.core.ga.trace

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import org.pastalab.fray.core.concurrency.operations.Operation
import org.pastalab.fray.core.concurrency.operations.RacingOperation

@Serializable data class ThreadId(val spawnPath: String, val name: String)

@Serializable data class Site(val method: String, val line: Int? = null)

@Serializable data class Resource(val kind: ResourceKind, val name: String)

enum class ResourceKind {
  FIELD,
  ARRAY,
  ATOMIC,
  LOCK,
  MONITOR,
  CONDITION,
  THREAD,
}

enum class Op {
  READ,
  WRITE,
  LOCK,
  UNLOCK,
  WAIT,
  NOTIFY,
  PARK,
  UNPARK,
  START,
  JOIN,
  YIELD,
  EXIT,
}

@Serializable
data class EventId(
    val thread: ThreadId,
    val site: Site,
    val op: Op,
    val resource: Resource?,
    val k: Int,
)

@Serializable data class Event(val step: Int, val id: EventId, val rating: Double = 1.0)

@Serializable
data class Decision(
    val step: Int,
    val pending: Map<ThreadId, Event>,
    val chosen: ThreadId,
    val preemptive: Boolean,
)

@Serializable
data class Observation(val step: Int, val thread: ThreadId, val key: String, val value: Long)

@Serializable data class Waypoint(val step: Int, val thread: ThreadId, val name: String)

@Serializable
sealed interface Outcome {
  @Serializable data object Pass : Outcome

  @Serializable data class Bug(val signature: String) : Outcome

  @Serializable data object Deadlock : Outcome

  @Serializable data object Timeout : Outcome
}

@Serializable
data class RunTrace(
    val decisions: List<Decision>,
    val events: List<Event>,
    val observations: List<Observation>,
    val waypoints: List<Waypoint>,
    @Transient val result: Any? = null,
    val outcome: Outcome,
    /** Fray's operation behind each event, by identity, for [conflicts]. */
    @Transient internal val operations: Map<Event, Operation?> = emptyMap(),
    /** The scheduled thread's event at every scheduling call, including repeats after a wake-up. */
    val schedule: List<EventId> = emptyList(),
    /** For each decision, the index in [schedule] of its scheduling call. */
    val decisionCalls: List<Int> = emptyList(),
    /** For a failed run, the thread that failed, as its events name it, when it can be told. */
    val failing: ThreadId? = null,
) {
  fun conflicts(a: Event, b: Event): Boolean {
    val x = operations[a] as? RacingOperation ?: return false
    val y = operations[b] ?: return false
    return x.isRacing(y)
  }

  /** Each event paired with the last earlier event of another thread that conflicts with it. */
  fun conflictingPairs(): List<Pair<Event, Event>> {
    val earlier = HashMap<Pair<Class<*>, Int>, MutableList<Event>>()
    val pairs = ArrayList<Pair<Event, Event>>()
    for (b in events) {
      val op = operations[b] as? RacingOperation ?: continue
      val group = earlier.getOrPut(op.javaClass to op.resource) { ArrayList() }
      group
          .lastOrNull { it.id.thread != b.id.thread && conflicts(it, b) }
          ?.let { pairs.add(it to b) }
      group.add(b)
    }
    return pairs
  }

  fun decidedAt(a: Event, b: Event): Int? {
    val (first, second) =
        if (events.indexOfFirst { it === a } <= events.indexOfFirst { it === b }) a to b else b to a
    val decision = decisions.getOrNull(first.step) ?: return null
    if (decision.pending[decision.chosen]?.id != first.id) return null
    return if (decision.pending.values.any { it.id == second.id }) decision.step else null
  }
}
