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
  fun aWildcardOverrideAppliesToEveryMatchingGeneAndAnExactOneWins() {
    val specs =
        effectiveParams(
            listOf(
                ParamSpec("shape.ADD.logWeight", -6.0..6.0, 0.0),
                ParamSpec("shape.RESET.logWeight", -6.0..6.0, 0.0),
                ParamSpec("shape.ADD.logStickiness", -4.0..6.0, 0.0),
            ),
            mapOf(
                "shape.*.logWeight" to ParamOverride(min = 0.0, max = 0.0, default = 0.0),
                "shape.RESET.logWeight" to ParamOverride(default = -2.0),
            ),
        )
    assertEquals(
        ParamSpec("shape.ADD.logWeight", 0.0..0.0, 0.0),
        specs.getValue("shape.ADD.logWeight"),
    )
    assertEquals(
        ParamSpec("shape.RESET.logWeight", -6.0..6.0, -2.0),
        specs.getValue("shape.RESET.logWeight"),
    )
    assertEquals(
        ParamSpec("shape.ADD.logStickiness", -4.0..6.0, 0.0),
        specs.getValue("shape.ADD.logStickiness"),
    )
  }

  @Test
  fun pctDepthIsAGeneInOneToTen() {
    assertEquals(listOf(ParamSpec("depth", 1.0..10.0, 3.0)), PctInterpreter().params)
  }
}
