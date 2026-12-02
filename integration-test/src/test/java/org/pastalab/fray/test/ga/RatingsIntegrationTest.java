package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.command.SystemTimeDelegateType;
import org.pastalab.fray.core.ga.DecisionLog;
import org.pastalab.fray.core.ga.GaInstaller;
import org.pastalab.fray.core.ga.trace.Decision;
import org.pastalab.fray.core.ga.trace.Event;
import org.pastalab.fray.core.ga.trace.ThreadId;

public class RatingsIntegrationTest {
  @TempDir Path tempDir;

  static final String LOG = "org.pastalab.fray.test.ga.NoisyLogger.log";

  private record Measured(double rate, GaRun run) {}

  private String ratings(String use) throws Exception {
    Path file = tempDir.resolve("NoisyLogger.deprioritize.conf");
    Files.writeString(file, "# test\n" + LOG + "    0.95\n    # appends to a log nobody reads\n");
    return "\"ratings\": {\"file\": \"" + file + "\", \"use\": \"" + use + "\"}";
  }

  /**
   * Over a campaign, at decisions where the thread that ran last is about to enter the log, the
   * share at which another thread is chosen.
   */
  private Measured measure(String config) throws Exception {
    int[] at = {0};
    int[] switched = {0};
    GaRun run =
        GaRun.run(
            tempDir,
            () -> NoisyLogger.main(null),
            300,
            DecodeTest.engine(),
            config,
            false,
            null,
            SystemTimeDelegateType.MOCK,
            trace -> {
              List<DecisionLog> logs =
                  GaInstaller.INSTANCE.getSession().getEngine().getLastRun().getDecisions();
              List<Decision> decisions = trace.getDecisions();
              for (int i = 0; i < decisions.size(); i++) {
                ThreadId last = logs.get(i).getRanLast();
                Event pending = last == null ? null : decisions.get(i).getPending().get(last);
                if (pending == null || !pending.getId().getSite().getMethod().equals(LOG)) continue;
                at[0]++;
                if (!decisions.get(i).getChosen().equals(last)) switched[0]++;
              }
            },
            true);
    return new Measured((double) switched[0] / at[0], run);
  }

  private void check(String name, Measured off, Measured on) throws Exception {
    System.out.printf(
        "%s: switch rate at the log, off %.4f, on %.4f%n", name, off.rate(), on.rate());
    assertTrue(on.rate() <= off.rate() / 5, name + ": off " + off.rate() + ", on " + on.rate());
    assertFalse(
        on.run().session.getEngine().getHallOfFame().getEntries().isEmpty(),
        name + ": the lost update was not found");
    String diagnostics =
        Files.readString(on.run().report.resolve("ga").resolve("diagnostics.jsonl"));
    assertTrue(diagnostics.contains("\"ratings\":{\"" + LOG + "\""), diagnostics);
  }

  @Test
  public void loggerIsDeprioritizedAndTheBugIsStillFound() throws Exception {
    check(
        "gate with pos",
        measure(DecodeTest.config(DecodeTest.named("pos"), ratings("off"))),
        measure(DecodeTest.config(DecodeTest.named("pos"), ratings("gate"))));
    check(
        "keys",
        measure(KeysTest.keys(KeysTest.NEUTRAL, ratings("off"))),
        measure(KeysTest.keys(KeysTest.NEUTRAL, ratings("auto"))));
  }
}
