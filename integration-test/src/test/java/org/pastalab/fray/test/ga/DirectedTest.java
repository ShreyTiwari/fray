package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.command.SystemTimeDelegateType;
import org.pastalab.fray.core.ga.trace.RunTrace;
import org.pastalab.fray.core.randomness.ControlledRandom;
import org.pastalab.fray.core.scheduler.POSScheduler;
import org.pastalab.fray.core.scheduler.Scheduler;

public class DirectedTest {
  @TempDir Path tempDir;

  static final String PROGRAM = CheckerBetweenWrites.class.getName();
  static final int RUNS = 2000;

  static final String HB =
      "{\"name\": \"hb\", \"use\": \"coverage\", \"kind\": \"hb_edge\", \"role\": \"objective\"}";

  private static String event(String thread, String method, String op, String field) {
    return String.format(
        "{\"thread\": \"%s\", \"site\": \"%s.%s\", \"op\": \"%s\", \"resource\": \"%s#%s\"}",
        thread, PROGRAM, method, op, PROGRAM, field);
  }

  /** The checker's two reads between the setter's two writes, written by hand. */
  static final String CONSTRAINTS =
      "{\"name\": \"between\", \"use\": \"constraints\", \"role\": \"objective\", \"constraints\": {"
          + "\"c1\": {\"before\": "
          + event("r.0", "set", "WRITE", "a")
          + ", \"after\": "
          + event("r.1", "check", "READ", "a")
          + "}, \"c2\": {\"before\": "
          + event("r.1", "check", "READ", "b")
          + ", \"after\": "
          + event("r.0", "set", "WRITE", "b")
          + "}}}";

  /** Runs up to [RUNS] until the first bug. */
  private GaRun untilBug(Scheduler scheduler, String config) throws Exception {
    return GaRun.run(
        tempDir,
        () -> CheckerBetweenWrites.main(null),
        RUNS,
        scheduler,
        config,
        false,
        null,
        SystemTimeDelegateType.MOCK,
        null);
  }

  /** How many runs it took to find the bug, or -1. */
  private static int runs(GaRun run) {
    return run.result == null ? -1 : run.traces.size();
  }

  private static double median(List<Integer> runs) {
    List<Integer> sorted = runs.stream().map(r -> r < 0 ? Integer.MAX_VALUE : r).sorted().toList();
    return sorted.get(sorted.size() / 2);
  }

  @Test
  public void constraintsGuideTheSearch() throws Exception {
    List<Integer> ga = new ArrayList<>();
    List<Integer> pos = new ArrayList<>();
    for (int seed = 1; seed <= 5; seed++) {
      GaRun run =
          untilBug(
              DecodeTest.engine(),
              GaRun.config(
                  "\"evaluators\": ["
                      + HB
                      + ", "
                      + CONSTRAINTS
                      + "], \"scheduler\": {\"seed\": "
                      + seed
                      + "}"));
      ga.add(runs(run));
      if (run.result != null) {
        RunTrace failed = run.traces.get(run.traces.size() - 1);
        assertEquals("r.1", failed.getFailing().getSpawnPath(), "the checker failed");
      }
      Map<String, Double> sat = run.session.getCampaign().meanValues("between");
      assertTrue(sat.get("sat.c1") > 0 && sat.get("sat.c2") > 0, "seed " + seed + ": " + sat);
      pos.add(
          runs(
              untilBug(
                  new POSScheduler(
                      new ControlledRandom(new ArrayList<>(), new ArrayList<>(), new Random(seed))),
                  GaRun.config(""))));
    }
    System.out.printf(
        "CheckerBetweenWrites, runs to the bug (-1: not in %d): GA %s, median %s; POS %s, median"
            + " %s%n",
        RUNS, ga, median(ga), pos, median(pos));
    assertTrue(ga.stream().allMatch(r -> r > 0), "GA " + ga);
  }
}
