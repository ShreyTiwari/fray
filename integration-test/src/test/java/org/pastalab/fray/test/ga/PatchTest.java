package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.command.SystemTimeDelegateType;
import org.pastalab.fray.core.ga.engine.HallEntry;

public class PatchTest {
  @TempDir Path tempDir;

  /** `bin/fray-ga constraints <entry>`: the entry's constraints as an evaluator section. */
  private static String constraintsSection(Path entry) throws Exception {
    Process p =
        new ProcessBuilder(
                Path.of("..", "bin", "fray-ga").toAbsolutePath().toString(),
                "constraints",
                entry.toString())
            .redirectErrorStream(true)
            .start();
    String out = new String(p.getInputStream().readAllBytes());
    assertEquals(0, p.waitFor(), out);
    return out;
  }

  private static GaRun campaign(Path dir, int runs, String config) throws Exception {
    return GaRun.run(
        dir,
        () -> LostUpdate.main(null),
        runs,
        DecodeTest.engine(),
        config,
        false,
        null,
        SystemTimeDelegateType.MOCK,
        null,
        true);
  }

  @Test
  public void reproducesAfterThePatch() throws Exception {
    GaRun found = campaign(tempDir, 400, GaRun.config("\"scheduler\": {\"seed\": 3}"));
    HallEntry failure =
        found.session.getEngine().getHallOfFame().getEntries().values().iterator().next();
    Path entry = found.report.resolve("ga").resolve("hall_of_fame").resolve("0.json");
    String section = constraintsSection(entry);
    System.out.println("constraints from the failing run of LostUpdate:\n" + section);
    // The failing check reads `value` in main: every constraint orders two events on it.
    Matcher resources = Pattern.compile("\"resource\": \"([^\"]*)\"").matcher(section);
    int ends = 0;
    while (resources.find()) {
      assertEquals(LostUpdate.class.getName() + "#value", resources.group(1), section);
      ends++;
    }
    assertTrue(ends > 0, section);

    List<Long> runs = new ArrayList<>();
    LostUpdate.patched = true;
    try {
      for (int seed = 1; seed <= 5; seed++) {
        GaRun patched =
            campaign(
                tempDir,
                200,
                GaRun.config(
                    "\"evaluators\": ["
                        + DirectedTest.HB
                        + ", "
                        + section
                        + "], \"scheduler\": {\"seed\": "
                        + seed
                        + ", \"seeding\": {\"import\": [\""
                        + entry
                        + "\"]}}"));
        HallEntry again =
            patched.session.getEngine().getHallOfFame().getEntries().get(failure.getSignature());
        assertNotNull(again, "seed " + seed + ": not reproduced in 200 runs");
        runs.add(again.getRun());
      }
    } finally {
      LostUpdate.patched = false;
    }
    System.out.println("LostUpdatePatched, run that reproduced the failure, seeds 1 to 5: " + runs);
    assertTrue(runs.stream().allMatch(r -> r < 200));
  }
}
