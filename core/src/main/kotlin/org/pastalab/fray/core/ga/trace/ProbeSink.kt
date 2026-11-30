package org.pastalab.fray.core.ga.trace

import org.pastalab.fray.runtime.FrayProbe

/** Records probe calls against the current decision step and the calling thread. */
class ProbeSink(private val threads: ThreadNamer, private val step: () -> Int) : FrayProbe.Sink {
  var observations = ArrayList<Observation>()
    private set

  var waypoints = ArrayList<Waypoint>()
    private set

  var result: Any? = null
    private set

  private var resultObservation: Observation? = null

  fun reset() {
    observations = ArrayList()
    waypoints = ArrayList()
    result = null
    resultObservation = null
  }

  /** The observations, with the result as one more under the key `result`. */
  fun allObservations(): List<Observation> = observations + listOfNotNull(resultObservation)

  fun add(observation: Observation) {
    observations.add(observation)
  }

  override fun observe(key: String, value: Long) {
    observations.add(Observation(step(), thread(), key, value))
  }

  override fun observe(key: String, value: String) = observe(key, fnv1a(value))

  override fun waypoint(name: String) {
    waypoints.add(Waypoint(step(), thread(), name))
  }

  override fun result(value: Any?) {
    result = value
    val hash =
        when (value) {
          is Long,
          is Int,
          is Short,
          is Byte -> (value as Number).toLong()
          else -> fnv1a(value.toString())
        }
    resultObservation = Observation(step(), thread(), "result", hash)
  }

  private fun thread() = threads.threadId(Thread.currentThread())
}

/** Stable 64-bit FNV-1a hash of a string, independent of `String.hashCode()`. */
fun fnv1a(text: String): Long {
  var hash = -0x340d631b7bdddcdbL
  for (c in text) {
    hash = hash xor c.code.toLong()
    hash *= 0x100000001b3L
  }
  return hash
}
