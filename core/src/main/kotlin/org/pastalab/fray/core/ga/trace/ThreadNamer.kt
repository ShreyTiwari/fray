package org.pastalab.fray.core.ga.trace

import org.pastalab.fray.core.ThreadContext
import org.pastalab.fray.core.concurrency.operations.ThreadStartOperation
import org.pastalab.fray.core.ga.config.ThreadIdentity

/**
 * Spawn paths (`r`, `r.0`, `r.1.0`): a child's ordinal is its rank by Fray index among its
 * siblings, which follows the parent's program order. Names have digit runs replaced by `*`, since
 * generated names such as `Thread-3` follow birth order.
 */
class ThreadNamer(private val identity: ThreadIdentity = ThreadIdentity.SPAWN_PATH) {
  private val parentOf = HashMap<Int, Int>()
  private val nameOf = HashMap<Int, String>()
  private val indexOf = java.util.IdentityHashMap<Thread, Int>()
  private var paths: Map<Int, String>? = null

  fun reset() {
    parentOf.clear()
    nameOf.clear()
    indexOf.clear()
    paths = null
  }

  fun observe(allThreads: Collection<ThreadContext>) {
    if (allThreads.size == nameOf.size) return
    for (t in allThreads) {
      if (nameOf.putIfAbsent(t.index, role(t.thread.name)) == null) {
        indexOf[t.thread] = t.index
        recordParent(t.index, (t.pendingOperation as? ThreadStartOperation)?.parentId ?: -1)
      }
    }
  }

  fun recordParent(index: Int, parentId: Int) {
    if (parentOf.putIfAbsent(index, parentId) == null) paths = null
  }

  fun pathOf(index: Int): String = (paths ?: rebuild().also { paths = it })[index] ?: "?$index"

  fun threadId(t: ThreadContext) = ThreadId(pathOf(t.index), nameOf[t.index] ?: role(t.thread.name))

  fun threadId(thread: Thread): ThreadId =
      indexOf[thread]?.let { ThreadId(pathOf(it), nameOf.getValue(it)) }
          ?: ThreadId("?", role(thread.name))

  /** The thread as named in an [EventId]. */
  fun eventThread(id: ThreadId): ThreadId =
      when (identity) {
        ThreadIdentity.SPAWN_PATH -> id
        ThreadIdentity.ROLE -> ThreadId("*", id.name)
        ThreadIdentity.NONE -> ThreadId("*", "*")
      }

  private fun rebuild(): Map<Int, String> {
    val indices = sortedSetOf<Int>()
    indices.addAll(parentOf.keys)
    parentOf.values.filter { it != -1 }.forEach { indices.add(it) }
    val result = HashMap<Int, String>()
    val nextOrdinal = HashMap<Int, Int>()
    for (i in indices) {
      val parent = parentOf[i] ?: -1
      result[i] =
          if (parent == -1) "r"
          else "${result[parent] ?: "r"}.${nextOrdinal.merge(parent, 1, Int::plus)!! - 1}"
    }
    return result
  }

  companion object {
    fun role(name: String) = name.replace(Regex("\\d+"), "*")
  }
}
