package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.ga.trace.RunTrace;
import org.pastalab.fray.core.observers.ScheduleRecording;
import org.pastalab.fray.core.randomness.ControlledRandom;
import org.pastalab.fray.core.scheduler.RandomScheduler;

public class ProbeTest {
  @TempDir Path tempDir;

  static final String COUNTER =
      GaRun.config(
          "\"evaluators\": [{\"name\": \"counter\", \"use\": \"coverage\", \"kind\": \"state\","
              + " \"key\": \"counter\", \"role\": \"objective\"}]");

  @Test
  public void stateFeaturesEqualReplayedHistories() throws Exception {
    GaRun run =
        GaRun.run(
            tempDir,
            () -> MiniCalculator.main(null),
            100,
            new RandomScheduler(),
            COUNTER,
            false,
            null);
    Set<Long> values = new HashSet<>();
    for (RunTrace trace : run.traces) {
      String history = (String) trace.getResult();
      assertEquals(
          history.length(),
          trace.getObservations().stream().filter(o -> o.getKey().equals("counter")).count());
      values.addAll(MiniCalculator.replay(history));
    }
    assertTrue(values.size() > 20, values.toString());
    assertEquals(values.size(), run.session.getCampaign().features("counter"));
  }

  @Test
  public void probeIsNotASchedulingPoint() throws Exception {
    for (int seed = 0; seed < 10; seed++) {
      List<ScheduleRecording> without =
          GaRun.run(tempDir, () -> MiniCalculator.main(null), 1, scheduler(seed), null, true, null)
              .recordings
              .get(0);
      List<ScheduleRecording> with =
          GaRun.run(
                  tempDir, () -> MiniCalculator.main(null), 1, scheduler(seed), COUNTER, true, null)
              .recordings
              .get(0);
      assertEquals(without, with);
    }
  }

  private static RandomScheduler scheduler(int seed) {
    return new RandomScheduler(
        new ControlledRandom(new ArrayList<>(), new ArrayList<>(), new Random(seed)));
  }
}
