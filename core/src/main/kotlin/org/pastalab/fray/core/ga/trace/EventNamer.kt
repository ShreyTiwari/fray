package org.pastalab.fray.core.ga.trace

import org.pastalab.fray.core.ThreadContext
import org.pastalab.fray.core.concurrency.operations.ConditionAwaitBlocked
import org.pastalab.fray.core.concurrency.operations.ConditionWakeBlocked
import org.pastalab.fray.core.concurrency.operations.CountDownLatchAwaitBlocking
import org.pastalab.fray.core.concurrency.operations.InterruptPendingOperation
import org.pastalab.fray.core.concurrency.operations.LockBlocked
import org.pastalab.fray.core.concurrency.operations.LockLockOperation
import org.pastalab.fray.core.concurrency.operations.MemoryOperation
import org.pastalab.fray.core.concurrency.operations.ObjectWaitBlocked
import org.pastalab.fray.core.concurrency.operations.ObjectWaitOperation
import org.pastalab.fray.core.concurrency.operations.ObjectWaitResumeWithoutBlockingOperation
import org.pastalab.fray.core.concurrency.operations.ObjectWakeBlocked
import org.pastalab.fray.core.concurrency.operations.Operation
import org.pastalab.fray.core.concurrency.operations.ParkBlocked
import org.pastalab.fray.core.concurrency.operations.ParkBlocking
import org.pastalab.fray.core.concurrency.operations.ReactiveBlockingBlocked
import org.pastalab.fray.core.concurrency.operations.ReactiveBlockingOperation
import org.pastalab.fray.core.concurrency.operations.ReactiveSelectorBlocked
import org.pastalab.fray.core.concurrency.operations.RunningOperation
import org.pastalab.fray.core.concurrency.operations.SelectorSelectBlocked
import org.pastalab.fray.core.concurrency.operations.SelectorSelectOperation
import org.pastalab.fray.core.concurrency.operations.ServerSocketChannelAcceptBlocked
import org.pastalab.fray.core.concurrency.operations.ServerSocketChannelAcceptOperation
import org.pastalab.fray.core.concurrency.operations.SleepBlockedOperation
import org.pastalab.fray.core.concurrency.operations.SocketChannelReadBlocked
import org.pastalab.fray.core.concurrency.operations.SocketChannelReadOperation
import org.pastalab.fray.core.concurrency.operations.ThreadResumeOperation
import org.pastalab.fray.core.concurrency.operations.ThreadStartOperation
import org.pastalab.fray.runtime.MemoryOpType

/**
 * Names each thread's pending operation as an [EventId]. A thread arriving at a scheduling point
 * gets a new event, or a `YIELD` if it arrives without a new operation. A thread whose operation is
 * replaced while it waits (a wake-up) continues its previous event.
 */
class EventNamer(private val threads: ThreadNamer, private val sites: Boolean = true) :
    MemoryHook.Sink {
  class Pending(val op: Operation, val id: EventId, val conflictOp: Operation?) {
    var executed = false
  }

  data class Row(val op: Op?, val kind: ResourceKind?)

  private val pending = HashMap<Int, Pending>()
  private val counts = HashMap<Int, HashMap<Triple<Site, Op, Resource?>, Int>>()
  private val lastMemory = ThreadLocal<Resource?>()

  fun reset() {
    pending.clear()
    counts.clear()
  }

  fun pendingOf(t: ThreadContext): Pending {
    val op = t.pendingOperation
    val prev = pending[t.index]
    val arriving = t.thread === Thread.currentThread()
    if (prev != null && prev.op === op && !(arriving && prev.executed)) return prev
    val row = OPERATIONS[op.javaClass] ?: CONTINUE
    val next =
        when {
          prev == null ->
              if (row.op == null) named(t, op, START_SITE, Op.YIELD, null, null)
              else named(t, op, if (arriving && op !is ThreadStartOperation) site() else START_SITE)
          arriving && (prev.op === op || row.op == null) ->
              named(t, op, site(), Op.YIELD, null, null)
          arriving -> named(t, op, site())
          else -> Pending(op, prev.id, prev.conflictOp).also { it.executed = prev.executed }
        }
    pending[t.index] = next
    return next
  }

  private fun named(t: ThreadContext, op: Operation, site: Site): Pending {
    val row = OPERATIONS.getValue(op.javaClass)
    return when (op) {
      is MemoryOperation ->
          named(
              t,
              op,
              site,
              if (op.type == MemoryOpType.MEMORY_WRITE) Op.WRITE else Op.READ,
              lastMemory.get() ?: Resource(ResourceKind.FIELD, ResourceKind.FIELD.name),
              op,
          )
      is LockLockOperation -> {
        val kind =
            if (op.name.startsWith("java.util.concurrent.locks.") || op.name == SEMAPHORE) {
              ResourceKind.LOCK
            } else {
              ResourceKind.MONITOR
            }
        named(t, op, site, Op.LOCK, Resource(kind, op.name), op)
      }
      else -> named(t, op, site, row.op!!, row.kind?.let { Resource(it, it.name) }, op)
    }
  }

  private fun named(
      t: ThreadContext,
      op: Operation,
      site: Site,
      kind: Op,
      resource: Resource?,
      conflictOp: Operation?,
  ): Pending {
    val k =
        counts.getOrPut(t.index) { HashMap() }.merge(Triple(site, kind, resource), 1, Int::plus)!!
    val thread = threads.eventThread(threads.threadId(t))
    return Pending(op, EventId(thread, site, kind, resource, k - 1), conflictOp)
  }

  private fun site(): Site =
      if (!sites) NO_SITE
      else
          Site(
              walker.walk { frames ->
                var firstLibraryMethod: String? = null
                for (frame in frames.iterator()) {
                  val className = frame.className
                  when {
                    FRAY.any { className.startsWith(it) } -> {}
                    LIBRARIES.any { className.startsWith(it) } ->
                        firstLibraryMethod = firstLibraryMethod ?: "$className.${frame.methodName}"
                    else -> return@walk "$className.${frame.methodName}"
                  }
                }
                firstLibraryMethod ?: NO_METHOD
              }
          )

  override fun field(obj: Any?, owner: String, name: String, type: MemoryOpType) {
    lastMemory.set(Resource(ResourceKind.FIELD, "${owner.replace('/', '.')}#$name"))
  }

  override fun atomic(obj: Any, type: MemoryOpType) {
    lastMemory.set(Resource(ResourceKind.ATOMIC, obj.javaClass.name))
  }

  override fun array(obj: Any, index: Int, type: MemoryOpType) {
    lastMemory.set(Resource(ResourceKind.ARRAY, obj.javaClass.typeName))
  }

  override fun unsafe(obj: Any, offset: Long, type: MemoryOpType) {
    val kind = if (obj.javaClass.isArray) ResourceKind.ARRAY else ResourceKind.ATOMIC
    lastMemory.set(Resource(kind, obj.javaClass.typeName))
  }

  companion object {
    val START_SITE = Site("java.lang.Thread.run")
    private val NO_SITE = Site("")
    private const val NO_METHOD = "(no method outside Fray)"
    private const val SEMAPHORE = "java.util.concurrent.Semaphore"
    private val CONTINUE = Row(null, null)
    private val walker = StackWalker.getInstance()

    val FRAY =
        listOf(
            "org.pastalab.fray.core.",
            "org.pastalab.fray.runtime.",
            "org.pastalab.fray.instrumentation.",
            "org.pastalab.fray.junit.",
            "org.pastalab.fray.rmi.",
        )
    val LIBRARIES = listOf("java.", "jdk.", "sun.", "com.sun.", "kotlin.")

    /** Whether [method] is the program's: neither in a library nor reached through Fray alone. */
    fun inProgram(method: String): Boolean =
        method != NO_METHOD && LIBRARIES.none { method.startsWith(it) }

    /** Every Fray operation and its event. A row without an [Op] continues the previous event. */
    internal val OPERATIONS: Map<Class<out Operation>, Row> =
        mapOf(
            MemoryOperation::class.java to Row(Op.READ, ResourceKind.FIELD),
            LockLockOperation::class.java to Row(Op.LOCK, ResourceKind.LOCK),
            ObjectWaitOperation::class.java to Row(Op.WAIT, ResourceKind.CONDITION),
            ParkBlocking::class.java to Row(Op.PARK, ResourceKind.THREAD),
            ThreadStartOperation::class.java to Row(Op.START, ResourceKind.THREAD),
            ReactiveBlockingOperation::class.java to Row(Op.READ, null),
            SelectorSelectOperation::class.java to Row(Op.READ, null),
            ServerSocketChannelAcceptOperation::class.java to Row(Op.READ, null),
            SocketChannelReadOperation::class.java to Row(Op.READ, null),
            ThreadResumeOperation::class.java to CONTINUE,
            ObjectWaitResumeWithoutBlockingOperation::class.java to CONTINUE,
            InterruptPendingOperation::class.java to CONTINUE,
            RunningOperation::class.java to CONTINUE,
            ObjectWakeBlocked::class.java to CONTINUE,
            ConditionWakeBlocked::class.java to CONTINUE,
            LockBlocked::class.java to CONTINUE,
            ParkBlocked::class.java to CONTINUE,
            SleepBlockedOperation::class.java to CONTINUE,
            ObjectWaitBlocked::class.java to CONTINUE,
            ConditionAwaitBlocked::class.java to CONTINUE,
            CountDownLatchAwaitBlocking::class.java to CONTINUE,
            ReactiveBlockingBlocked::class.java to CONTINUE,
            ReactiveSelectorBlocked::class.java to CONTINUE,
            SelectorSelectBlocked::class.java to CONTINUE,
            ServerSocketChannelAcceptBlocked::class.java to CONTINUE,
            SocketChannelReadBlocked::class.java to CONTINUE,
        )
  }
}
