package org.pastalab.fray.test.ga;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.pastalab.fray.core.TestRunner;
import org.pastalab.fray.core.ThreadContext;
import org.pastalab.fray.core.command.Configuration;
import org.pastalab.fray.core.command.ExecutionInfo;
import org.pastalab.fray.core.command.LambdaExecutor;
import org.pastalab.fray.core.command.NetworkDelegateType;
import org.pastalab.fray.core.command.SystemTimeDelegateType;
import org.pastalab.fray.core.ga.GaInstaller;
import org.pastalab.fray.core.ga.GaSession;
import org.pastalab.fray.core.ga.trace.RunTrace;
import org.pastalab.fray.core.observers.ScheduleRecorder;
import org.pastalab.fray.core.observers.ScheduleRecording;
import org.pastalab.fray.core.observers.TimelineCoverageType;
import org.pastalab.fray.core.randomness.ControlledRandomProvider;
import org.pastalab.fray.core.scheduler.Scheduler;
import org.pastalab.fray.rmi.ScheduleObserver;
import org.pastalab.fray.rmi.TestStatusObserver;

/** Runs a program under Fray, optionally with the GA config set, and keeps what each run gave. */
public class GaRun {
  public interface Program {
    void run() throws Exception;
  }

  public final List<RunTrace> traces = new ArrayList<>();
  public final List<List<ScheduleRecording>> recordings = new ArrayList<>();
  public Throwable result;
  public String log;
  public Path report;

  public GaSession session;

  public static final String TASK = config("");

  /** A config with the test task and the given extra top-level entries. */
  public static String config(String extra) {
    return "{\"task\": {\"program\": {\"classpath\": \"cp\", \"main\": \"Main\"},"
        + " \"resources\": {\"wall_clock\": \"1m\", \"cores\": 1}}"
        + (extra.isEmpty() ? "" : ", " + extra)
        + "}";
  }

  public static GaRun run(
      Path dir,
      Program program,
      int iterations,
      Scheduler scheduler,
      String gaConfig,
      boolean record,
      ScheduleObserver<ThreadContext> observer)
      throws Exception {
    return run(
        dir,
        program,
        iterations,
        scheduler,
        gaConfig,
        record,
        observer,
        SystemTimeDelegateType.MOCK,
        null);
  }

  /** As above, with the time delegate, and [onTrace] receiving traces instead of [traces]. */
  public static GaRun run(
      Path dir,
      Program program,
      int iterations,
      Scheduler scheduler,
      String gaConfig,
      boolean record,
      ScheduleObserver<ThreadContext> observer,
      SystemTimeDelegateType time,
      Consumer<RunTrace> onTrace)
      throws Exception {
    return run(
        dir, program, iterations, scheduler, gaConfig, record, observer, time, onTrace, false);
  }

  /** As above; with [explore], the campaign goes on after a bug, as `--explore` does. */
  public static GaRun run(
      Path dir,
      Program program,
      int iterations,
      Scheduler scheduler,
      String gaConfig,
      boolean record,
      ScheduleObserver<ThreadContext> observer,
      SystemTimeDelegateType time,
      Consumer<RunTrace> onTrace,
      boolean explore)
      throws Exception {
    GaRun run = new GaRun();
    Path report = Files.createTempDirectory(dir, "report");
    run.report = report;
    if (gaConfig != null) {
      Path config = Files.createTempFile(dir, "ga", ".json");
      Files.writeString(config, gaConfig);
      System.setProperty("fray.ga.config", config.toString());
    }
    System.setProperty("fray.recordSchedule", Boolean.toString(record));
    try {
      Configuration config = configuration(report, program, iterations, scheduler, time, explore);
      if (gaConfig != null) {
        run.session = GaInstaller.INSTANCE.getSession();
        run.session.getRecorder().getListeners().add(onTrace != null ? onTrace : run.traces::add);
      }
      config.getTestStatusObservers().add(new Snapshot(config, run.recordings));
      if (observer != null) {
        config.getScheduleObservers().add(observer);
      }
      run.result = new TestRunner(config).run();
      run.log = Files.readString(report.resolve("fray.log"));
      return run;
    } finally {
      System.clearProperty("fray.ga.config");
      System.clearProperty("fray.ga.capture");
      System.clearProperty("fray.recordSchedule");
    }
  }

  private static Configuration configuration(
      Path report,
      Program program,
      int iterations,
      Scheduler scheduler,
      SystemTimeDelegateType time,
      boolean explore) {
    return new Configuration(
        new ExecutionInfo(
            new LambdaExecutor(
                () -> {
                  try {
                    program.run();
                  } catch (Exception e) {
                    throw new RuntimeException(e);
                  }
                  return null;
                }),
            false,
            false,
            -1),
        report,
        iterations,
        600,
        scheduler,
        new ControlledRandomProvider(),
        true,
        explore,
        true,
        false,
        false,
        false,
        NetworkDelegateType.PROACTIVE,
        time,
        100_000L,
        true,
        false,
        true,
        false,
        false,
        false,
        TimelineCoverageType.NONE);
  }

  private record Snapshot(Configuration config, List<List<ScheduleRecording>> out)
      implements TestStatusObserver {
    @Override
    public void onExecutionStart() {}

    @Override
    public void onReportError(Throwable throwable) {}

    @Override
    public void onExecutionDone(Throwable bugFound) {
      config.getScheduleObservers().stream()
          .filter(o -> o instanceof ScheduleRecorder)
          .findFirst()
          .ifPresent(o -> out.add(new ArrayList<>(((ScheduleRecorder) o).getRecordings())));
    }

    @Override
    public void saveToReportFolder(Path path) {}
  }
}
