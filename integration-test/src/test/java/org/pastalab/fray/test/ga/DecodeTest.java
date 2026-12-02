package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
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
import org.pastalab.fray.core.ga.GeneticScheduler;
import org.pastalab.fray.core.ga.eval.Evaluator;
import org.pastalab.fray.core.ga.genome.DrawSource;
import org.pastalab.fray.core.ga.genome.Genome;
import org.pastalab.fray.core.ga.genome.Scope;
import org.pastalab.fray.core.ga.trace.Event;
import org.pastalab.fray.core.ga.trace.EventId;
import org.pastalab.fray.core.ga.trace.Outcome;
import org.pastalab.fray.core.ga.trace.RunTrace;
import org.pastalab.fray.core.observers.ScheduleRecording;
import org.pastalab.fray.core.randomness.ControlledRandom;
import org.pastalab.fray.core.scheduler.POSScheduler;
import org.pastalab.fray.core.scheduler.RandomScheduler;
import org.pastalab.fray.core.scheduler.Scheduler;

public class DecodeTest {
  @TempDir Path tempDir;

  static final String EVALUATORS =
      "\"evaluators\": ["
          + "{\"name\": \"hb\", \"use\": \"coverage\", \"kind\": \"hb_edge\", \"role\": \"objective\"},"
          + "{\"name\": \"result\", \"use\": \"coverage\", \"kind\": \"state\", \"key\": \"result\","
          + " \"role\": \"objective\"},"
          + "{\"name\": \"counter\", \"use\": \"coverage\", \"kind\": \"state\", \"key\": \"counter\","
          + " \"role\": \"measure\"},"
          + "{\"name\": \"hbclass\", \"use\": \"coverage\", \"kind\": \"hb_class\", \"role\": \"measure\"}]";

  /**
   * A config with [interpreter] (a JSON object) and further scheduler entries. Every run decodes a
   * random genome: no generation ends, so nothing is bred, and there are no baseline immigrants.
   */
  static String config(String interpreter, String scheduler) {
    return GaRun.config(
        EVALUATORS
            + ", \"diagnostics\": {\"every_runs\": 5}"
            + ", \"scheduler\": {\"interpreter\": "
            + interpreter
            + ", \"population\": {\"generation\": 1000000}"
            + ", \"operators\": {\"immigrant\": {\"from\": []}}"
            + (scheduler.isEmpty() ? "" : ", " + scheduler)
            + "}");
  }

  static String named(String name) {
    return "{\"name\": \"" + name + "\"}";
  }

  static String plugin(Class<?> clazz) {
    return "{\"class\": \"" + clazz.getName() + "\"}";
  }

  static GeneticScheduler engine() {
    return new GeneticScheduler(new ControlledRandom());
  }

  private Path genomeFile(String name, long seed) throws Exception {
    Genome genome =
        new Genome(Map.of(), List.of(new DrawSource(Scope.All.INSTANCE, seed)), Map.of(), Set.of());
    Path file = tempDir.resolve(name + ".genome.json");
    Files.writeString(file, genome.toJson());
    return file;
  }

  @Test
  public void sameGenomeSameRun() throws Exception {
    Map<String, GaRun.Program> programs = new LinkedHashMap<>();
    programs.put("TwoWriters", () -> TwoWriters.main(null));
    programs.put("MiniCalculator", () -> MiniCalculator.main(null));
    programs.put("SpawnRace", () -> SpawnRace.main(null));
    programs.put("SpuriousWakeups", () -> SpuriousWakeups.main(null));
    for (String interpreter : List.of("random", "pos", "pct", "surw")) {
      for (Map.Entry<String, GaRun.Program> p : programs.entrySet()) {
        // PCT sets its step estimate in run 0; SURW its interesting operations in run 0 and its
        // thread weights in run 1. From then on a genome decodes to the same run.
        int first = interpreter.equals("pct") ? 1 : interpreter.equals("surw") ? 2 : 0;
        Path genome = genomeFile(interpreter + p.getKey(), 7);
        GaRun run =
            GaRun.run(
                tempDir,
                p.getValue(),
                first + 5,
                engine(),
                config(named(interpreter), "\"replay\": \"" + genome + "\""),
                false,
                null);
        assertEquals(first + 5, run.traces.size());
        RunTrace reference = run.traces.get(first);
        String where = interpreter + " on " + p.getKey();
        assertTrue(reference.getDecisions().size() > 0, where);
        for (RunTrace trace : run.traces.subList(first + 1, first + 5)) {
          assertEquals(threadDecisions(reference), threadDecisions(trace), where);
          assertEquals(reference.getObservations(), trace.getObservations(), where);
          assertEquals(reference.getResult(), trace.getResult(), where);
        }
      }
    }
  }

  /**
   * Each decision's enabled threads, chosen thread and preemption. Event names are left out: the
   * main thread's events inside the JDK vary with JVM-wide state (class initialization in a JVM's
   * first run, a shared map at ForkJoinPool shutdown), which no genome controls.
   */
  static List<String> threadDecisions(RunTrace trace) {
    return trace.getDecisions().stream()
        .map(
            d -> d.getPending().keySet() + " -> " + d.getChosen() + (d.getPreemptive() ? " *" : ""))
        .toList();
  }

  @Test
  public void adaptersSampleLikeFray() throws Exception {
    for (String name : List.of("pos", "random")) {
      Scheduler fray = name.equals("pos") ? new POSScheduler() : new RandomScheduler();
      Map<Long, Integer> ours = classes(engine(), config(named(name), ""));
      Map<Long, Integer> theirs = classes(fray, config(named(name), ""));
      double distance = totalVariation(ours, theirs);
      System.out.printf(
          "adapter %s: %d classes, Fray %d classes, total variation %.4f%n",
          name, ours.size(), theirs.size(), distance);
      assertTrue(distance < 0.05, name + ": " + distance);
    }
  }

  private Map<Long, Integer> classes(Scheduler scheduler, String config) throws Exception {
    Map<Long, Integer> counts = new HashMap<>();
    GaRun.run(
        tempDir,
        () -> TwoWriters.main(null),
        RUNS,
        scheduler,
        config,
        false,
        null,
        SystemTimeDelegateType.MOCK,
        trace -> {
          Evaluator hbclass = GaInstaller.INSTANCE.getSession().getEvaluators().get("hbclass");
          Long c = hbclass.extract(trace).getFeatures().keySet().iterator().next();
          counts.merge(c, 1, Integer::sum);
        });
    return counts;
  }

  static final int RUNS = 20_000;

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

  @Test
  public void interpreterExceptionIsNotABug() throws Exception {
    GaRun run =
        GaRun.run(
            tempDir,
            () -> MiniCalculator.main(null),
            20,
            engine(),
            config(plugin(ThrowingInterpreter.class), ""),
            false,
            null);
    assertNull(run.result);
    assertEquals(20, run.traces.size());
    for (RunTrace trace : run.traces) {
      assertEquals(Outcome.Pass.INSTANCE, trace.getOutcome());
    }
    assertEquals(20, run.session.getEngine().getInterpreterErrors());
  }

  @Test
  public void epsilonGivesFullSupport() throws Exception {
    assertTrue(hbClasses(0.2) > 1);
    assertEquals(1, hbClasses(0.0));
  }

  /** Distinct orders of the two writers' events, which only scheduling decides. */
  private int hbClasses(double epsilon) throws Exception {
    GaRun run =
        GaRun.run(
            tempDir,
            () -> TwoWriters.main(null),
            2000,
            engine(),
            config(plugin(FirstThread.class), "\"epsilon\": " + epsilon),
            false,
            null);
    Set<List<EventId>> orders = new HashSet<>();
    for (RunTrace trace : run.traces) {
      orders.add(
          trace.getEvents().stream()
              .map(Event::getId)
              .filter(id -> !id.getThread().getSpawnPath().equals("r"))
              .toList());
    }
    return orders.size();
  }

  @Test
  public void savedGenomeReplaysTheBug() throws Exception {
    GaRun campaign =
        GaRun.run(
            tempDir,
            () -> LostUpdate.main(null),
            1000,
            engine(),
            config(named("pos"), ""),
            true,
            null);
    assertNotNull(campaign.result);
    RunTrace failing = campaign.traces.get(campaign.traces.size() - 1);
    assertInstanceOf(Outcome.Bug.class, failing.getOutcome());
    List<ScheduleRecording> recorded = campaign.recordings.get(campaign.recordings.size() - 1);

    Path saved = tempDir.resolve("failing.genome.json");
    Files.writeString(saved, campaign.session.getEngine().getLastRun().getGenome().toJson());
    GaRun replay =
        GaRun.run(
            tempDir,
            () -> LostUpdate.main(null),
            1,
            engine(),
            config(named("pos"), "\"replay\": \"" + saved + "\""),
            true,
            null);
    assertEquals(failing.getOutcome(), replay.traces.get(0).getOutcome());
    assertEquals(recorded, replay.recordings.get(0));
  }

  @Test
  public void determinismCheckReportsAClock() throws Exception {
    GaRun clock =
        GaRun.run(
            tempDir,
            () -> ClockBranch.main(null),
            20,
            engine(),
            config(named("random"), ""),
            false,
            null,
            SystemTimeDelegateType.NONE,
            null);
    assertEquals(20, clock.traces.size());
    assertTrue(diagnostics(clock).contains("\"determinism\":\"failed\""), diagnostics(clock));

    GaRun steady =
        GaRun.run(
            tempDir,
            () -> TwoWriters.main(null),
            20,
            engine(),
            config(named("random"), ""),
            false,
            null);
    assertTrue(diagnostics(steady).contains("\"determinism\":\"passed\""), diagnostics(steady));
  }

  private static String diagnostics(GaRun run) throws Exception {
    return Files.readString(run.report.resolve("ga").resolve("diagnostics.jsonl"));
  }
}
