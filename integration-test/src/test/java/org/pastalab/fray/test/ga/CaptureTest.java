package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.ga.trace.EventId;
import org.pastalab.fray.core.ga.trace.Observation;
import org.pastalab.fray.core.ga.trace.Op;
import org.pastalab.fray.core.ga.trace.Resource;
import org.pastalab.fray.core.ga.trace.RunTrace;
import org.pastalab.fray.core.observers.ScheduleRecording;
import org.pastalab.fray.core.randomness.ControlledRandom;
import org.pastalab.fray.core.scheduler.RandomScheduler;

/**
 * A class is instrumented once per JVM, by the capture set when it first loads, so each test runs
 * with capture on before any run without it.
 */
public class CaptureTest {
  @TempDir Path tempDir;

  private static final String COUNTER =
      "{\"name\": \"counter\", \"use\": \"coverage\", \"kind\": \"state\", \"key\": \"counter\","
          + " \"role\": \"objective\"}";

  private static final String SCHEDULE_VALUE =
      GaRun.config(
          "\"feedback\": {\"capture\": [{\"field\": \"org.pastalab.fray.test.ga.PlainCounter#value\","
              + " \"mode\": \"schedule\"}]}");

  private static final String WATCH_COUNTER =
      GaRun.config(
          "\"feedback\": {\"capture\": [{\"field\":"
              + " \"org.pastalab.fray.test.ga.MiniCalculatorNoProbe#value\", \"mode\": \"watch\","
              + " \"key\": \"counter\"}]}, \"evaluators\": ["
              + COUNTER
              + "]");

  private static final String PROBE_COUNTER = GaRun.config("\"evaluators\": [" + COUNTER + "]");

  private static final Resource VALUE =
      new Resource(
          org.pastalab.fray.core.ga.trace.ResourceKind.FIELD,
          "org.pastalab.fray.test.ga.PlainCounter#value");

  private static Set<Op> opsOnValue(RunTrace trace) {
    return trace.getEvents().stream()
        .map(e -> e.getId())
        .filter(id -> VALUE.equals(id.getResource()))
        .map(EventId::getOp)
        .collect(Collectors.toSet());
  }

  private static List<Long> counterValues(RunTrace trace) {
    return trace.getObservations().stream()
        .filter(o -> o.getKey().equals("counter"))
        .map(Observation::getValue)
        .toList();
  }

  private static RandomScheduler scheduler(int seed) {
    return new RandomScheduler(
        new ControlledRandom(new ArrayList<>(), new ArrayList<>(), new Random(seed)));
  }

  @Test
  public void scheduleMakesTheLostUpdateReachable() throws Exception {
    GaRun with =
        GaRun.run(
            tempDir,
            () -> PlainCounter.main(null),
            500,
            new RandomScheduler(),
            SCHEDULE_VALUE,
            false,
            null);
    assertNotNull(with.result);
    assertTrue(with.result.getMessage().contains("lost update"), with.result.toString());
    assertEquals(Set.of(Op.READ, Op.WRITE), opsOnValue(with.traces.get(with.traces.size() - 1)));

    GaRun without =
        GaRun.run(
            tempDir,
            () -> PlainCounter.main(null),
            500,
            new RandomScheduler(),
            GaRun.TASK,
            false,
            null);
    assertNull(without.result);
    assertEquals(500, without.traces.size());
    for (RunTrace trace : without.traces) {
      assertEquals(Set.of(), opsOnValue(trace));
    }
  }

  @Test
  public void watchAddsNoDecision() throws Exception {
    for (int seed = 0; seed < 10; seed++) {
      List<ScheduleRecording> with =
          GaRun.run(
                  tempDir,
                  () -> MiniCalculatorNoProbe.main(null),
                  1,
                  scheduler(seed),
                  WATCH_COUNTER,
                  true,
                  null)
              .recordings
              .get(0);
      List<ScheduleRecording> without =
          GaRun.run(
                  tempDir,
                  () -> MiniCalculatorNoProbe.main(null),
                  1,
                  scheduler(seed),
                  null,
                  true,
                  null)
              .recordings
              .get(0);
      assertEquals(without, with);
    }
  }

  @Test
  public void watchSeesEveryValueIncludingTheLast() throws Exception {
    MiniCalculatorNoProbe.histories.clear();
    GaRun run =
        GaRun.run(
            tempDir,
            () -> MiniCalculatorNoProbe.main(null),
            100,
            new RandomScheduler(),
            WATCH_COUNTER,
            false,
            null);
    assertEquals(100, MiniCalculatorNoProbe.histories.size());
    for (int i = 0; i < 100; i++) {
      String history = MiniCalculatorNoProbe.histories.get(i);
      assertEquals(100, history.length());
      assertEquals(MiniCalculator.replay(history), counterValues(run.traces.get(i)));
    }
  }

  @Test
  public void watchAgreesWithProbe() throws Exception {
    for (int seed = 0; seed < 10; seed++) {
      GaRun watched =
          GaRun.run(
              tempDir,
              () -> MiniCalculatorNoProbe.main(null),
              1,
              scheduler(seed),
              WATCH_COUNTER,
              false,
              null);
      GaRun probed =
          GaRun.run(
              tempDir,
              () -> MiniCalculator.main(null),
              1,
              scheduler(seed),
              PROBE_COUNTER,
              false,
              null);
      assertEquals(
          probed
              .session
              .getEvaluators()
              .get("counter")
              .extract(probed.traces.get(0))
              .getFeatures()
              .keySet(),
          watched
              .session
              .getEvaluators()
              .get("counter")
              .extract(watched.traces.get(0))
              .getFeatures()
              .keySet());
    }
  }
}
