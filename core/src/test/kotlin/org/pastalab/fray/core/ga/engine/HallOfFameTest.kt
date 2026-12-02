package org.pastalab.fray.core.ga.engine

import kotlin.test.Test
import kotlin.test.assertEquals

class HallOfFameTest {
  @Test
  fun anEntryFromAnOlderBuildLoads() {
    // Builds between Phase 9 and its cuts saved each bug's ordering constraints with it.
    val json =
        """{"signature": "Deadlock", "run": 4, "wall_s": 0.5, "interpreter": {"name": "keys"},
            "genome": {"sources": [{"scope": {"type": "all"}, "seed": 7}]},
            "constraints": {"c1": {"before": {"op": "READ"}, "after": {"op": "WRITE"}}}}"""
    val entry = HallOfFame.JSON.decodeFromString(HallEntry.serializer(), json)
    assertEquals("Deadlock", entry.signature)
    assertEquals(4L, entry.run)
  }
}
