package org.pastalab.fray.core.ga.trace

import org.pastalab.fray.instrumentation.base.memory.CaptureScope
import org.pastalab.fray.runtime.MemoryOpType

/** Called by `RunContext` at each memory entry point; a no-op unless a sink is set. */
object MemoryHook {
  interface Sink {
    fun field(obj: Any?, owner: String, name: String, type: MemoryOpType)

    fun atomic(obj: Any, type: MemoryOpType)

    fun array(obj: Any, index: Int, type: MemoryOpType)

    fun unsafe(obj: Any, offset: Long, type: MemoryOpType)
  }

  @Volatile var sink: Sink? = null

  /**
   * Returns whether the field is captured in `schedule` mode, so its access is a scheduling point.
   */
  fun field(obj: Any?, owner: String, name: String, type: MemoryOpType): Boolean {
    val s = sink ?: return false
    s.field(obj, owner, name, type)
    return CaptureScope.schedules(owner, name)
  }

  fun atomic(obj: Any, type: MemoryOpType) {
    sink?.atomic(obj, type)
  }

  fun array(obj: Any, index: Int, type: MemoryOpType) {
    sink?.array(obj, index, type)
  }

  fun unsafe(obj: Any, offset: Long, type: MemoryOpType) {
    sink?.unsafe(obj, offset, type)
  }
}
