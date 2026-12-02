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
import org.pastalab.fray.core.ga.RunDecoder;
import org.pastalab.fray.core.ga.genome.DrawKey;
import org.pastalab.fray.core.ga.trace.Decision;
import org.pastalab.fray.core.ga.trace.Event;
import org.pastalab.fray.core.ga.trace.ThreadId;

public class RatingsIntegrationTest {
  @TempDir Path tempDir;

  static final String LOG = "org.pastalab.fray.test.ga.NoisyLogger.log";

  static final String THREE = "org.pastalab.fray.test.ga.ThreeLoggers.log";

  private record Measured(double rate, GaRun run, int gateDraws) {}

  private String ratings(String method, String use) throws Exception {
    Path file = Files.createTempFile(tempDir, "deprioritize", ".conf");
    Files.writeString(
        file, "# test\n" + method + "    0.95\n    # appends to a log nobody reads\n");
    return "\"ratings\": {\"file\": \"" + file + "\", \"use\": \"" + use + "\"}";
  }

  private String ratings(String use) throws Exception {
    return ratings(LOG, use);
  }

  /**
   * Over a campaign, at decisions where the thread that ran last is about to enter the log, the
   * share at which another thread is chosen.
   */
  private Measured measure(String config) throws Exception {
    return measure(() -> NoisyLogger.main(null), LOG, config, 0);
  }

  /** As above, for [method]; with [threads] above 0, only at decisions with that many enabled. */
  private Measured measure(GaRun.Program program, String method, String config, int threads)
      throws Exception {
    int[] at = {0};
    int[] switched = {0};
    int[] gates = {0};
    GaRun run =
        GaRun.run(
            tempDir,
            program,
            300,
            DecodeTest.engine(),
            config,
            false,
            null,
            SystemTimeDelegateType.MOCK,
            trace -> {
              RunDecoder decoder = GaInstaller.INSTANCE.getSession().getEngine().getLastRun();
              List<DecisionLog> logs = decoder.getDecisions();
              for (List<DrawKey> keys : decoder.getConsulted()) {
                for (DrawKey key : keys) {
                  if (key instanceof DrawKey.Named n && n.getName().equals("gate")) gates[0]++;
                }
              }
              List<Decision> decisions = trace.getDecisions();
              for (int i = 0; i < decisions.size(); i++) {
                ThreadId last = logs.get(i).getRanLast();
                Event pending = last == null ? null : decisions.get(i).getPending().get(last);
                if (pending == null || !pending.getId().getSite().getMethod().equals(method))
                  continue;
                if (threads > 0 && decisions.get(i).getPending().size() != threads) continue;
                at[0]++;
                if (!decisions.get(i).getChosen().equals(last)) switched[0]++;
              }
            },
            true);
    return new Measured((double) switched[0] / at[0], run, gates[0]);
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
        measure(KeysTest.keys(KeysTest.NEUTRAL, ratings("interpreter"))));
  }

  /**
   * The real gate under the random interpreter, at decisions where three threads are enabled and
   * the one that ran last is about to enter the log: it switches with probability s · 2/3, about
   * 0.04 for s = 0.0595.
   */
  @Test
  public void gateSwitchRateWithTheRandomInterpreter() throws Exception {
    Measured gate =
        measure(
            () -> ThreeLoggers.main(null),
            THREE,
            DecodeTest.config(DecodeTest.named("random"), ratings(THREE, "gate")),
            3);
    System.out.printf("random with the gate: switch rate %.4f%n", gate.rate());
    assertTrue(gate.rate() >= 0.03 && gate.rate() <= 0.05, "switch rate " + gate.rate());
    assertTrue(gate.gateDraws() > 0, "no gate draw was recorded");
  }
}
