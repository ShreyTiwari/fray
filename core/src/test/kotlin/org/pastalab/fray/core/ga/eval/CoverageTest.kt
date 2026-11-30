package org.pastalab.fray.core.ga.eval

import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.pastalab.fray.core.concurrency.operations.MemoryOperation
import org.pastalab.fray.core.concurrency.operations.Operation
import org.pastalab.fray.core.ga.config.EvaluatorConfig
import org.pastalab.fray.core.ga.config.Role
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Observation
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.Resource
import org.pastalab.fray.core.ga.trace.ResourceKind
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.Site
import org.pastalab.fray.core.ga.trace.ThreadId
import org.pastalab.fray.runtime.MemoryOpType

class CoverageTest {
  private val x = Resource(ResourceKind.FIELD, "C#x")
  private val y = Resource(ResourceKind.FIELD, "C#y")

  private fun id(thread: String, site: String, op: Op, k: Int = 0, resource: Resource = x) =
      EventId(ThreadId(thread, thread), Site(site), op, resource, k)

  private fun read(resource: Int) = MemoryOperation(resource, MemoryOpType.MEMORY_READ)

  private fun write(resource: Int) = MemoryOperation(resource, MemoryOpType.MEMORY_WRITE)

  private fun trace(vararg events: Pair<EventId, Operation>): RunTrace {
    val operations = IdentityHashMap<Event, Operation?>()
    val list = events.mapIndexed { i, (id, op) -> Event(i, id).also { operations[it] = op } }
    return RunTrace(emptyList(), list, emptyList(), emptyList(), null, Outcome.Pass, operations)
  }

  private fun coverage(
      kind: String,
      writesToReads: Boolean = false,
      occurrence: Boolean = false,
      bucket: String = "exact",
  ) =
      Coverage(
          EvaluatorConfig(
              "c",
              "coverage",
              kind = kind,
              key = "v",
              role = Role.OBJECTIVE,
              writesToReads = writesToReads,
              occurrence = occurrence,
              bucket = bucket,
          )
      )

  private val a = id("t1", "s1", Op.WRITE)
  private val b = id("t2", "s2", Op.READ)
  private val c = id("t2", "s3", Op.WRITE)
  private val d = id("t1", "s4", Op.READ)
  private val fourEvents = trace(a to write(1), b to read(1), c to write(1), d to read(1))

  @Test
  fun hbEdges() {
    assertEquals(
        setOf(
            Coverage.hbEdge(a, b, false),
            Coverage.hbEdge(a, c, false),
            Coverage.hbEdge(c, d, false),
        ),
        coverage("hb_edge").extract(fourEvents).features.keys,
    )
  }

  @Test
  fun writesToReads() {
    assertEquals(
        setOf(Coverage.hbEdge(a, b, false), Coverage.hbEdge(c, d, false)),
        coverage("hb_edge", writesToReads = true).extract(fourEvents).features.keys,
    )
  }

  @Test
  fun occurrence() {
    val w0 = id("t1", "s1", Op.WRITE, k = 0)
    val r0 = id("t2", "s2", Op.READ, k = 0)
    val w1 = id("t1", "s1", Op.WRITE, k = 1)
    val r1 = id("t2", "s2", Op.READ, k = 1)
    val repeated = trace(w0 to write(1), r0 to read(1), w1 to write(1), r1 to read(1))
    val merged = coverage("hb_edge").extract(repeated).features
    assertEquals(setOf(Coverage.hbEdge(w0, r0, false), Coverage.hbEdge(r0, w1, false)), merged.keys)
    assertEquals(2, merged[Coverage.hbEdge(w0, r0, false)])
    assertEquals(
        setOf(
            Coverage.hbEdge(w0, r0, true),
            Coverage.hbEdge(r0, w1, true),
            Coverage.hbEdge(w1, r1, true),
        ),
        coverage("hb_edge", occurrence = true).extract(repeated).features.keys,
    )
  }

  @Test
  fun stateBuckets() {
    val values = listOf(3L, 5L, 100L, -7L)
    val run =
        RunTrace(
            emptyList(),
            emptyList(),
            values.map { Observation(0, ThreadId("r", "main"), "v", it) },
            emptyList(),
            null,
            Outcome.Pass,
        )
    fun buckets(vararg b: Long) = b.map { Coverage.stateFeature("v", it) }.toSet()
    assertEquals(buckets(3, 5, 100, -7), coverage("state").extract(run).features.keys)
    assertEquals(
        buckets(0, 10, -1),
        coverage("state", bucket = "width(10)").extract(run).features.keys,
    )
    assertEquals(
        buckets(2, 3, 7, -3),
        coverage("state", bucket = "log2").extract(run).features.keys,
    )
  }

  @Test
  fun hbClassIgnoresIndependentOrder() {
    val hbClass = coverage("hb_class")
    val writeX = id("t1", "s1", Op.WRITE)
    val readY = id("t2", "s2", Op.READ, resource = y)
    val readX = id("t2", "s2", Op.READ)
    assertEquals(
        hbClass.extract(trace(writeX to write(1), readY to read(2))).features,
        hbClass.extract(trace(readY to read(2), writeX to write(1))).features,
    )
    assertNotEquals(
        hbClass.extract(trace(writeX to write(1), readX to read(1))).features,
        hbClass.extract(trace(readX to read(1), writeX to write(1))).features,
    )
  }
}
