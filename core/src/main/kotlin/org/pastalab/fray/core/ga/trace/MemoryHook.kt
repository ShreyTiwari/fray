package org.pastalab.fray.core.ga.trace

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

  fun field(obj: Any?, owner: String, name: String, type: MemoryOpType) {
    sink?.field(obj, owner, name, type)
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
