package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.command.SystemTimeDelegateType;
import org.pastalab.fray.core.ga.GaInstaller;
import org.pastalab.fray.core.ga.RunDecoder;
import org.pastalab.fray.core.ga.eval.Evaluator;
import org.pastalab.fray.core.ga.genome.DrawKey;
import org.pastalab.fray.core.ga.genome.DrawSource;
import org.pastalab.fray.core.ga.genome.Genome;
import org.pastalab.fray.core.ga.genome.Scope;
import org.pastalab.fray.core.ga.interp.Keys;
import org.pastalab.fray.core.ga.interp.ParamSpec;
import org.pastalab.fray.core.ga.trace.Decision;
import org.pastalab.fray.core.ga.trace.Event;
import org.pastalab.fray.core.ga.trace.Op;
import org.pastalab.fray.core.ga.trace.ResourceKind;
import org.pastalab.fray.core.ga.trace.RunTrace;
import org.pastalab.fray.core.ga.trace.ThreadId;
import org.pastalab.fray.core.scheduler.POSScheduler;
import org.pastalab.fray.core.scheduler.RandomScheduler;
import org.pastalab.fray.core.scheduler.Scheduler;

public class KeysTest {
  @TempDir Path tempDir;

  static final String NEUTRAL = "\"shape.*\": {\"min\": 0, \"max\": 0, \"default\": 0}";

  /** The keys interpreter with these gene overrides, and ε = 0. */
  static String keys(String params, String scheduler) {
    return DecodeTest.config(
        "{\"name\": \"keys\", \"params\": {" + params + "}}",
        "\"epsilon\": 0" + (scheduler.isEmpty() ? "" : ", " + scheduler));
  }

  static String fixed(String gene, double value) {
    return "\""
        + gene
        + "\": {\"min\": "
        + value
        + ", \"max\": "
        + value
        + ", \"default\": "
        + value
        + "}";
  }

  private GaRun run(GaRun.Program program, int runs, String config) throws Exception {
    return GaRun.run(tempDir, program, runs, DecodeTest.engine(), config, false, null);
  }

  /** Over all runs, the share of decisions at which the thread that ran last was switched out. */
  private static double switchShare(GaRun run) {
    long switches = 0;
    long decisions = 0;
    for (RunTrace trace : run.traces) {
      for (Decision d : trace.getDecisions()) {
        decisions++;
        if (d.getPreemptive()) switches++;
      }
    }
    return (double) switches / decisions;
  }

  @Test
  public void neutralGenesSwitchOften() throws Exception {
    double share = switchShare(run(() -> MiniCalculator.main(null), 200, keys(NEUTRAL, "")));
    System.out.printf("neutral genes: switch share %.3f%n", share);
    assertTrue(share > 0.6, "switch share " + share);
  }

  @Test
  public void highStickinessLengthensStretches() throws Exception {
    String params =
        "\"shape.*.logWeight\": {\"min\": 0, \"max\": 0, \"default\": 0}, "
            + "\"shape.*.logStickiness\": {\"min\": 3, \"max\": 3, \"default\": 3}";
    double share = switchShare(run(() -> MiniCalculator.main(null), 200, keys(params, "")));
    System.out.printf("logStickiness 3: switch share %.3f%n", share);
    assertTrue(share < 0.2, "switch share " + share);
  }

  /** The mean position of Reset operations in the histories, as a fraction of their length. */
  private static double resetPosition(GaRun run) {
    double sum = 0;
    int count = 0;
    for (RunTrace trace : run.traces) {
      String history = (String) trace.getResult();
      for (int i = 0; i < history.length(); i++) {
        if (history.charAt(i) == 'R') {
          sum += (i + 0.5) / history.length();
          count++;
        }
      }
    }
    return sum / count;
  }

  @Test
  public void lowWeightDefersItsGroup() throws Exception {
    String low = fixed("shape.RESET.logWeight", Math.log(0.1)) + ", " + NEUTRAL;
    double deferred = resetPosition(run(() -> MiniCalculator.main(null), 200, keys(low, "")));
    double neutral = resetPosition(run(() -> MiniCalculator.main(null), 200, keys(NEUTRAL, "")));
    System.out.printf("Reset position: weight 0.1 %.3f, neutral %.3f%n", deferred, neutral);
    assertTrue(deferred > 0.75, "deferred " + deferred);
    assertTrue(Math.abs(neutral - 0.5) < 0.05, "neutral " + neutral);
  }

  @Test
  public void neutralGenesSampleLikePos() throws Exception {
    Map<String, GaRun.Program> programs = new LinkedHashMap<>();
    programs.put("TwoWriters", () -> TwoWriters.main(null));
    programs.put("ThreeLocks", () -> ThreeLocks.main(null));
    for (Map.Entry<String, GaRun.Program> p : programs.entrySet()) {
      // A program's first runs in a JVM take one-time paths (class initialization, first lock
      // contention) that add events; warm both schedulers up before sampling.
      run(p.getValue(), 500, keys(NEUTRAL, ""));
      GaRun.run(tempDir, p.getValue(), 500, new POSScheduler(), keys(NEUTRAL, ""), false, null);
      Map<Long, Integer> ours = classes(p.getValue(), DecodeTest.engine(), keys(NEUTRAL, ""));
      Map<Long, Integer> pos = classes(p.getValue(), new POSScheduler(), keys(NEUTRAL, ""));
      double distance = totalVariation(ours, pos);
      System.out.printf(
          "keys vs POS on %s: %d and %d classes, total variation %.4f%n",
          p.getKey(), ours.size(), pos.size(), distance);
      assertEquals(pos.keySet(), ours.keySet(), p.getKey());
      // POS keeps a thread's priority across its non-racing operations, while keys draws per
      // event. ThreeLocks has many non-racing operations (starts, wake-ups); its distance is
      // reported, not asserted.
      if (p.getKey().equals("TwoWriters")) {
        assertTrue(distance < 0.05, p.getKey() + ": " + distance);
      }
    }
  }

  private Map<Long, Integer> classes(GaRun.Program program, Scheduler scheduler, String config)
      throws Exception {
    Map<Long, Integer> counts = new HashMap<>();
    GaRun.run(
        tempDir,
        program,
        20_000,
        scheduler,
        config,
        false,
        null,
        SystemTimeDelegateType.MOCK,
        trace -> {
          Evaluator hbclass = GaInstaller.INSTANCE.getSession().getEvaluators().get("hbclass");
          counts.merge(
              hbclass.extract(trace).getFeatures().keySet().iterator().next(), 1, Integer::sum);
        });
    return counts;
  }

  private static double totalVariation(Map<Long, Integer> a, Map<Long, Integer> b) {
    double na = a.values().stream().mapToInt(Integer::intValue).sum();
    double nb = b.values().stream().mapToInt(Integer::intValue).sum();
    Set<Long> keys = new HashSet<>(a.keySet());
    keys.addAll(b.keySet());
    double sum = 0;
    for (Long k : keys) {
      sum += Math.abs(a.getOrDefault(k, 0) / na - b.getOrDefault(k, 0) / nb);
    }
    return sum / 2;
  }

  private Path genomeFile(Genome genome) throws Exception {
    Path file = Files.createTempFile(tempDir, "genome", ".json");
    Files.writeString(file, genome.toJson());
    return file;
  }

  static Genome seeded(long seed) {
    return new Genome(
        Map.of(), List.of(new DrawSource(Scope.All.INSTANCE, seed)), Map.of(), Set.of());
  }

  @Test
  public void sameGenomeSameRun() throws Exception {
    Map<String, GaRun.Program> programs = new LinkedHashMap<>();
    programs.put("TwoWriters", () -> TwoWriters.main(null));
    programs.put("MiniCalculator", () -> MiniCalculator.main(null));
    programs.put("SpawnRace", () -> SpawnRace.main(null));
    programs.put("SpuriousWakeups", () -> SpuriousWakeups.main(null));
    for (Map.Entry<String, GaRun.Program> p : programs.entrySet()) {
      Path genome = genomeFile(seeded(7));
      GaRun run = run(p.getValue(), 6, keys("", "\"replay\": \"" + genome + "\""));
      // Run 0 can be a JVM's first, whose class initialization renames the main thread's events.
      RunTrace reference = run.traces.get(1);
      for (RunTrace trace : run.traces.subList(2, 6)) {
        assertEquals(
            DecodeTest.threadDecisions(reference), DecodeTest.threadDecisions(trace), p.getKey());
        assertEquals(reference.getObservations(), trace.getObservations(), p.getKey());
        assertEquals(reference.getResult(), trace.getResult(), p.getKey());
      }
    }
  }

  @Test
  public void pinnedDrawsAreNotRedrawn() throws Exception {
    GaRun baseline =
        GaRun.run(
            tempDir,
            () -> MiniCalculator.main(null),
            2,
            new RandomScheduler(),
            keys("", ""),
            false,
            null);
    Genome imported = new Keys().importRun(baseline.traces.get(1));
    GaRun decoded =
        run(
            () -> MiniCalculator.main(null),
            1,
            keys("", "\"replay\": \"" + genomeFile(imported) + "\""));
    RunDecoder run = decoded.session.getEngine().getLastRun();
    int pinnedConsulted = 0;
    for (List<DrawKey> keys : run.getConsulted()) {
      for (DrawKey key : keys) {
        if (key instanceof DrawKey.Event e
            && imported.getPinned().contains(new DrawKey.Event(e.getId(), 0))) {
          pinnedConsulted++;
          assertTrue(imported.getPinned().contains(e), "redrawn: " + key);
        }
      }
    }
    assertTrue(pinnedConsulted > 0);
  }

  /**
   * With sticky threads, at a decision between the two LOCK events won by the writer that ran last,
   * whose key is scaled by its stickiness, swapping them reverses their order.
   */
  @Test
  public void swapReversesOneRace() throws Exception {
    String sticky =
        "\"shape.*.logWeight\": {\"min\": 0, \"max\": 0, \"default\": 0}, "
            + "\"shape.*.logStickiness\": {\"min\": 3, \"max\": 3, \"default\": 3}";
    for (long seed = 0; seed < 200; seed++) {
      Path parentFile = genomeFile(seeded(seed));
      GaRun parent =
          run(() -> TwoWriters.main(null), 2, keys(sticky, "\"replay\": \"" + parentFile + "\""));
      RunTrace trace = parent.traces.get(1);
      RunDecoder decoder = parent.session.getEngine().getLastRun();
      List<Event> locks = lockEvents(trace);
      Integer step = trace.decidedAt(locks.get(0), locks.get(1));
      if (step == null) continue;
      ThreadId ta = threadOf(trace.getDecisions().get(step), locks.get(0));
      ThreadId tb = threadOf(trace.getDecisions().get(step), locks.get(1));
      ThreadId ranLast = decoder.getDecisions().get(step).getRanLast();
      // The case where exchanging draws alone fails: the thread that ran last won the race.
      if (!trace.getDecisions().get(step).getChosen().equals(ranLast)) continue;

      Keys keys = (Keys) parent.session.getEngine().getInterpreter();
      Map<String, ParamSpec> specs = parent.session.getEngine().getParams();
      DrawKey.Event first = consulted(decoder, step, locks.get(0));
      DrawKey.Event second = consulted(decoder, step, locks.get(1));
      Genome child =
          Keys.swap(
              decoder.getGenome(),
              first,
              second,
              16,
              keys.factor(decoder.getGenome(), ta, ta.equals(ranLast), specs::get),
              keys.factor(decoder.getGenome(), tb, tb.equals(ranLast), specs::get));
      Path childFile = genomeFile(child);
      GaRun swapped =
          run(() -> TwoWriters.main(null), 2, keys(sticky, "\"replay\": \"" + childFile + "\""));
      List<Event> after = lockEvents(swapped.traces.get(1));
      assertEquals(locks.get(1).getId(), after.get(0).getId(), "seed " + seed);
      assertEquals(locks.get(0).getId(), after.get(1).getId(), "seed " + seed);
      return;
    }
    throw new AssertionError("no seed in 0..199 had the LOCK race right after one of its threads");
  }

  private static ThreadId threadOf(Decision decision, Event event) {
    for (Map.Entry<ThreadId, Event> e : decision.getPending().entrySet()) {
      if (e.getValue().getId().equals(event.getId())) return e.getKey();
    }
    throw new AssertionError(event.getId() + " not pending at " + decision.getStep());
  }

  private static List<Event> lockEvents(RunTrace trace) {
    List<Event> locks = new ArrayList<>();
    for (Event e : trace.getEvents()) {
      if (e.getId().getOp() == Op.LOCK && e.getId().getResource().getKind() == ResourceKind.LOCK) {
        locks.add(e);
      }
    }
    assertEquals(2, locks.size());
    return locks;
  }

  /** The draw key the interpreter consulted for [event] at decision [step]. */
  private static DrawKey.Event consulted(RunDecoder decoder, int step, Event event) {
    for (DrawKey key : decoder.getConsulted().get(step)) {
      if (key instanceof DrawKey.Event e && e.getId().equals(event.getId())) return e;
    }
    throw new AssertionError("no draw consulted for " + event.getId() + " at " + step);
  }
}
