package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.ThreadContext;
import org.pastalab.fray.core.ga.trace.Decision;
import org.pastalab.fray.core.ga.trace.Event;
import org.pastalab.fray.core.ga.trace.EventId;
import org.pastalab.fray.core.ga.trace.Op;
import org.pastalab.fray.core.ga.trace.ResourceKind;
import org.pastalab.fray.core.ga.trace.RunTrace;
import org.pastalab.fray.core.ga.trace.ThreadId;
import org.pastalab.fray.core.observers.ScheduleRecording;
import org.pastalab.fray.core.randomness.ControlledRandom;
import org.pastalab.fray.core.scheduler.RandomScheduler;
import org.pastalab.fray.rmi.ScheduleObserver;

public class TraceTest {
  @TempDir Path tempDir;

  private static List<EventId> ids(RunTrace trace) {
    return trace.getEvents().stream().map(Event::getId).toList();
  }

  @Test
  public void eventNamesAreTheSameInEveryRun() throws Exception {
    GaRun run =
        GaRun.run(
            tempDir,
            () -> TwoWriters.main(null),
            200,
            new RandomScheduler(),
            GaRun.TASK,
            false,
            null);
    assertEquals(200, run.traces.size());
    Set<EventId> first = writerIds(run.traces.get(0));
    assertEquals(10, first.size(), first.toString());
    for (RunTrace trace : run.traces) {
      assertEquals(first, writerIds(trace));
    }
  }

  private static Set<EventId> writerIds(RunTrace trace) {
    return ids(trace).stream()
        .filter(id -> Set.of("r.0", "r.1").contains(id.getThread().getSpawnPath()))
        .collect(Collectors.toSet());
  }

  @Test
  public void spawnPathsDoNotFollowBirthOrder() throws Exception {
    Set<Integer> childOfBIndex = new HashSet<>();
    ScheduleObserver<ThreadContext> observer =
        new ScheduleObserver<>() {
          @Override
          public void onNewSchedule(
              List<? extends ThreadContext> enabled,
              Collection<? extends ThreadContext> all,
              ThreadContext scheduled) {
            for (ThreadContext t : all) {
              if (t.getThread().getName().equals("B-child")) {
                childOfBIndex.add(t.getIndex());
              }
            }
          }

          @Override
          public void onContextSwitch(ThreadContext current, ThreadContext next) {}
        };
    GaRun run =
        GaRun.run(
            tempDir,
            () -> SpawnRace.main(null),
            200,
            new RandomScheduler(),
            GaRun.TASK,
            false,
            observer);
    for (RunTrace trace : run.traces) {
      Set<ThreadId> threads =
          ids(trace).stream().map(EventId::getThread).collect(Collectors.toSet());
      assertEquals(
          Set.of("r", "r.0", "r.1", "r.0.0", "r.1.0"),
          threads.stream().map(ThreadId::getSpawnPath).collect(Collectors.toSet()));
      assertTrue(threads.contains(new ThreadId("r.1.0", "B-child")), threads.toString());
    }
    assertTrue(childOfBIndex.size() >= 2, childOfBIndex.toString());
  }

  @Test
  public void decisionsMatchFraysRecording() throws Exception {
    GaRun run =
        GaRun.run(
            tempDir,
            () -> SpawnRace.main(null),
            100,
            new RandomScheduler(),
            GaRun.TASK,
            true,
            null);
    assertEquals(100, run.recordings.size());
    for (int i = 0; i < run.traces.size(); i++) {
      List<Decision> decisions = run.traces.get(i).getDecisions();
      List<ScheduleRecording> recordings = run.recordings.get(i);
      assertEquals(recordings.size(), decisions.size());
      assertTrue(decisions.size() > 0);
      Map<ThreadId, Integer> toIndex = new HashMap<>();
      Map<Integer, ThreadId> toThread = new HashMap<>();
      for (int j = 0; j < decisions.size(); j++) {
        Decision d = decisions.get(j);
        ScheduleRecording r = recordings.get(j);
        assertEquals(r.getEnabled().size(), d.getPending().size());
        assertEquals(
            r.getScheduled(), toIndex.computeIfAbsent(d.getChosen(), k -> r.getScheduled()));
        assertEquals(d.getChosen(), toThread.computeIfAbsent(r.getScheduled(), k -> d.getChosen()));
      }
    }
  }

  @Test
  public void yieldIsItsOwnEvent() throws Exception {
    GaRun run =
        GaRun.run(
            tempDir, () -> Yielder.main(null), 100, new RandomScheduler(), GaRun.TASK, false, null);
    for (RunTrace trace : run.traces) {
      List<EventId> ids = ids(trace);
      assertEquals(ids.size(), new HashSet<>(ids).size(), ids.toString());
      for (String path : List.of("r.0", "r.1")) {
        List<Op> ops =
            ids.stream()
                .filter(id -> id.getThread().getSpawnPath().equals(path))
                .map(EventId::getOp)
                .toList();
        assertEquals(1, ops.stream().filter(op -> op == Op.YIELD).count(), ops.toString());
        assertTrue(ops.indexOf(Op.YIELD) < ops.indexOf(Op.WRITE), ops.toString());
      }
    }
  }

  @Test
  public void decidedAtFindsTheRace() throws Exception {
    GaRun run =
        GaRun.run(
            tempDir,
            () -> TwoWriters.main(null),
            200,
            new RandomScheduler(),
            GaRun.TASK,
            false,
            null);
    int decided = 0;
    for (RunTrace trace : run.traces) {
      List<Event> locks =
          trace.getEvents().stream()
              .filter(e -> e.getId().getOp() == Op.LOCK)
              .filter(e -> e.getId().getResource().getKind() == ResourceKind.LOCK)
              .toList();
      assertEquals(2, locks.size());
      assertTrue(trace.conflicts(locks.get(0), locks.get(1)));
      Integer step = trace.decidedAt(locks.get(0), locks.get(1));
      if (step != null) {
        decided++;
        Decision d = trace.getDecisions().get(step);
        Set<EventId> pending =
            d.getPending().values().stream().map(Event::getId).collect(Collectors.toSet());
        assertTrue(
            pending.contains(locks.get(0).getId()) && pending.contains(locks.get(1).getId()));
        assertEquals(locks.get(0).getId(), d.getPending().get(d.getChosen()).getId());
      }
    }
    assertTrue(decided > 0);
  }

  @Test
  public void recorderDoesNotChangeTheSchedule() throws Exception {
    for (GaRun.Program program :
        List.<GaRun.Program>of(() -> TwoWriters.main(null), () -> SpawnRace.main(null))) {
      for (int seed = 0; seed < 20; seed++) {
        List<ScheduleRecording> without =
            GaRun.run(tempDir, program, 1, scheduler(seed), null, true, null).recordings.get(0);
        List<ScheduleRecording> with =
            GaRun.run(tempDir, program, 1, scheduler(seed), GaRun.TASK, true, null)
                .recordings
                .get(0);
        assertEquals(without, with);
      }
    }
  }

  private static RandomScheduler scheduler(int seed) {
    return new RandomScheduler(
        new ControlledRandom(new ArrayList<>(), new ArrayList<>(), new Random(seed)));
  }
}
