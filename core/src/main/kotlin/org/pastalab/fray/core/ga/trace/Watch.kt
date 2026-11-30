package org.pastalab.fray.core.ga.trace

import java.lang.reflect.Field
import org.pastalab.fray.instrumentation.base.memory.CaptureScope

/**
 * Observes `watch`-captured fields. A write is remembered, and the field is read at the next
 * scheduling step (or at the end of the run), when the write and anything after it have happened.
 */
class Watch(
    private val threads: ThreadNamer,
    private val step: () -> Int,
    private val record: (Observation) -> Unit,
) {
  private class Write(val obj: Any?, val owner: String, val name: String, val key: String) {
    var step = 0
    var thread = ThreadId("?", "?")
  }

  private val writes = ArrayList<Write>()
  private val fields = HashMap<Pair<Class<*>, String>, Field?>()

  fun write(obj: Any?, owner: String, name: String) {
    val key = CaptureScope.watchKey(owner, name) ?: return
    val w =
        writes.firstOrNull { it.obj === obj && it.owner == owner && it.name == name }
            ?: Write(obj, owner, name, key).also { writes.add(it) }
    w.step = step()
    w.thread = threads.threadId(Thread.currentThread())
  }

  fun flush() {
    for (w in writes) {
      val value = runCatching { read(w) }.getOrNull() ?: continue
      record(Observation(w.step, w.thread, w.key, value))
    }
    writes.clear()
  }

  private fun read(w: Write): Long? {
    val cls =
        w.obj?.javaClass
            ?: Class.forName(
                w.owner.replace('/', '.'),
                false,
                Thread.currentThread().contextClassLoader,
            )
    val field = fields.getOrPut(cls to w.name) { find(cls, w.name)?.apply { isAccessible = true } }
    return field?.let { toLong(it.get(w.obj)) }
  }

  private fun find(cls: Class<*>, name: String): Field? =
      generateSequence(cls) { it.superclass }
          .firstNotNullOfOrNull { c -> c.declaredFields.firstOrNull { it.name == name } }

  private fun toLong(v: Any?): Long =
      when (v) {
        null -> 0
        is Boolean -> if (v) 1 else 0
        is Char -> v.code.toLong()
        is Double -> java.lang.Double.doubleToLongBits(v)
        is Float -> java.lang.Float.floatToIntBits(v).toLong()
        is Number -> v.toLong()
        else -> fnv1a(v.toString())
      }
}
