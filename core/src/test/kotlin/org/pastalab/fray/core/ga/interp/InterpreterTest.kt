package org.pastalab.fray.core.ga.interp

import kotlin.test.Test
import kotlin.test.assertEquals
import org.pastalab.fray.core.ga.config.ParamOverride

class InterpreterTest {
  @Test
  fun configOverridesAGenesRangeAndDefault() {
    val specs =
        effectiveParams(
            listOf(ParamSpec("depth", 1.0..10.0, 3.0), ParamSpec("other", 0.0..1.0, 0.5)),
            mapOf("depth" to ParamOverride(min = 2.0, max = 4.0, default = 2.0)),
        )
    assertEquals(ParamSpec("depth", 2.0..4.0, 2.0), specs.getValue("depth"))
    assertEquals(ParamSpec("other", 0.0..1.0, 0.5), specs.getValue("other"))
  }

  @Test
  fun pctDepthIsAGeneInOneToTen() {
    assertEquals(listOf(ParamSpec("depth", 1.0..10.0, 3.0)), PctInterpreter().params)
  }
}
