package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.command.SystemTimeDelegateType;
import org.pastalab.fray.core.ga.GaInstaller;
import org.pastalab.fray.core.ga.genome.Genome;
import org.pastalab.fray.core.ga.interp.Keys;
import org.pastalab.fray.core.ga.trace.Decision;
import org.pastalab.fray.core.ga.trace.Event;
import org.pastalab.fray.core.ga.trace.EventId;
import org.pastalab.fray.core.ga.trace.EventNamer;
import org.pastalab.fray.core.ga.trace.Outcome;
import org.pastalab.fray.core.ga.trace.RunTrace;
import org.pastalab.fray.core.ga.trace.ThreadId;

public class ImportTest {
  @TempDir Path tempDir;

  private RunTrace decode(GaRun.Program program, Genome genome) throws Exception {
    Path file = Files.createTempFile(tempDir, "imported", ".json");
    Files.writeString(file, genome.toJson());
    GaRun run =
        GaRun.run(
            tempDir,
            program,
            1,
            DecodeTest.engine(),
            KeysTest.keys("", "\"replay\": \"" + file + "\""),
            false,
            null);
    lastFound = run.session.getEngine().getImportFound();
    return run.traces.get(0);
  }

  private Double lastFound;

  private static List<ThreadId> chosen(RunTrace trace) {
    return trace.getDecisions().stream().map(Decision::getChosen).toList();
  }

  /**
   * Runs [program] under a Fray scheduler as an interpreter, keeping each run's trace and genome.
   * Fray's own schedulers draw spurious wake-ups and their choices from one stream, which a trace
   * does not record; through the adapters, those draws stay in the genome, and import carries them.
   */
  private List<Map.Entry<RunTrace, Genome>> recordUnder(
      String scheduler, GaRun.Program program, int runs) throws Exception {
    List<Map.Entry<RunTrace, Genome>> recorded = new ArrayList<>();
    GaRun.run(
        tempDir,
        program,
        runs,
        DecodeTest.engine(),
        DecodeTest.config(DecodeTest.named(scheduler), ""),
        false,
        null,
        SystemTimeDelegateType.MOCK,
        trace ->
            recorded.add(
                Map.entry(
                    trace,
                    GaInstaller.INSTANCE.getSession().getEngine().getCurrent().getGenome())));
    return recorded;
  }

  private static Genome imported(Map.Entry<RunTrace, Genome> run) {
    return new Keys().importRun(run.getKey()).withRuntimeOf(run.getValue());
  }

  @Test
  public void importReproducesBaselineRuns() throws Exception {
    Map<String, GaRun.Program> programs = new LinkedHashMap<>();
    programs.put("TwoWriters", () -> TwoWriters.main(null));
    programs.put("MiniCalculator", () -> MiniCalculator.main(null));
    programs.put("SpawnRace", () -> SpawnRace.main(null));
    for (Map.Entry<String, GaRun.Program> p : programs.entrySet()) {
      for (String scheduler : List.of("random", "pos", "pct")) {
        // Run 0 is left out: in a JVM's first run, class initialization renames main's events.
        for (Map.Entry<RunTrace, Genome> run :
            recordUnder(scheduler, p.getValue(), 51).subList(1, 51)) {
          RunTrace decoded = decode(p.getValue(), imported(run));
          String where = scheduler + " on " + p.getKey();
          assertEquals(chosen(run.getKey()), chosen(decoded), where);
          assertEquals(workerEvents(run.getKey()), workerEvents(decoded), where);
          assertEquals(run.getKey().getOutcome(), decoded.getOutcome(), where);
          assertEquals(run.getKey().getResult(), decoded.getResult(), where);
        }
      }
    }
  }

  @Test
  public void importSurvivesAddedEvents() throws Exception {
    // One entry point for both versions, so that the recording and the patched run load the
    // same classes at the same site.
    GaRun.Program program = () -> LostUpdate.main(null);
    // The first failure in a JVM also links the failing check's string concatenation, which adds
    // main-thread events no later run has; record a second failure.
    recordUnder("pos", program, 1000);
    List<Map.Entry<RunTrace, Genome>> campaign = recordUnder("pos", program, 1000);
    Map.Entry<RunTrace, Genome> failing = campaign.get(campaign.size() - 1);
    assertInstanceOf(Outcome.Bug.class, failing.getKey().getOutcome());

    RunTrace patched;
    LostUpdate.patched = true;
    try {
      patched = decode(program, imported(failing));
    } finally {
      LostUpdate.patched = false;
    }
    // Events at JDK sites ran with no program frame (thread teardown); they vary with JVM state.
    List<EventId> recorded = inProgram(ids(failing.getKey()));
    Set<EventId> recordedSet = Set.copyOf(recorded);
    List<EventId> kept = inProgram(ids(patched)).stream().filter(recordedSet::contains).toList();
    System.out.printf(
        "patched run: %d recorded events, %d events, %d new, found share %.3f%n",
        recorded.size(),
        patched.getEvents().size(),
        patched.getEvents().size() - kept.size(),
        lastFound);
    Set<EventId> patchedSet = Set.copyOf(ids(patched));
    recorded.stream()
        .filter(id -> !patchedSet.contains(id))
        .forEach(id -> System.out.println("missing " + id));
    ids(patched).stream()
        .filter(id -> !recordedSet.contains(id))
        .forEach(id -> System.out.println("new " + id));
    assertEquals(recorded, kept);
    assertTrue(patched.getEvents().size() > kept.size(), "the patch added no event");
    assertEquals(1.0, lastFound);
    assertEquals(failing.getKey().getOutcome(), patched.getOutcome());
  }

  private static List<EventId> inProgram(List<EventId> ids) {
    return ids.stream()
        .filter(
            id ->
                EventNamer.Companion.getLIBRARIES().stream()
                    .noneMatch(id.getSite().getMethod()::startsWith))
        .toList();
  }

  /** The events of every thread but main, in order: the program's own interleaving. */
  private static List<EventId> workerEvents(RunTrace trace) {
    return ids(trace).stream().filter(id -> !id.getThread().getSpawnPath().equals("r")).toList();
  }

  private static List<EventId> ids(RunTrace trace) {
    return trace.getEvents().stream().map(Event::getId).collect(Collectors.toList());
  }
}
