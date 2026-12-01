package org.pastalab.fray.instrumentation.base.memory

/**
 * The plain fields a GA config watches, read from the system property `fray.ga.capture`: entries
 * separated by `;`, each `pkg.Class#field [key]`. A watched field is observed, never scheduled.
 */
object CaptureScope {
  const val PROPERTY = "fray.ga.capture"

  private class Snapshot(val raw: String?, val keys: Map<String, Map<String, String?>>)

  @Volatile private var snapshot = Snapshot(null, emptyMap())

  /** Whether [owner]`#`[name] is watched; [owner] is an internal name. */
  fun matches(owner: String, name: String) = current().keys[owner]?.containsKey(name) == true

  /** The observation key of a watched field, or null if it is not watched. */
  fun watchKey(owner: String, name: String): String? {
    val keys = current().keys[owner] ?: return null
    if (!keys.containsKey(name)) return null
    return keys[name] ?: "${owner.replace('/', '.')}#$name"
  }

  private fun current(): Snapshot {
    val raw = System.getProperty(PROPERTY)
    val s = snapshot
    return if (raw == s.raw) s else parse(raw).also { snapshot = it }
  }

  private fun parse(raw: String?): Snapshot {
    val keys = HashMap<String, HashMap<String, String?>>()
    for (item in raw.orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }) {
      val parts = item.split(' ')
      val owner = parts[0].substringBefore('#').replace('.', '/')
      keys.getOrPut(owner) { HashMap() }[parts[0].substringAfter('#')] = parts.getOrNull(1)
    }
    return Snapshot(raw, keys)
  }
}
