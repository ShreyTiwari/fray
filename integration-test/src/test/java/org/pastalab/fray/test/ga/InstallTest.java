package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.TestRunner;
import org.pastalab.fray.core.command.Configuration;
import org.pastalab.fray.core.command.ExecutionInfo;
import org.pastalab.fray.core.command.LambdaExecutor;
import org.pastalab.fray.core.command.NetworkDelegateType;
import org.pastalab.fray.core.command.SystemTimeDelegateType;
import org.pastalab.fray.core.ga.GaInstaller;
import org.pastalab.fray.core.observers.TimelineCoverageType;
import org.pastalab.fray.core.randomness.ControlledRandomProvider;
import org.pastalab.fray.core.scheduler.RandomScheduler;

public class InstallTest {
  @TempDir Path tempDir;

  private String runTwoWriters(Path report) throws Throwable {
    Configuration config =
        new Configuration(
            new ExecutionInfo(
                new LambdaExecutor(
                    () -> {
                      try {
                        TwoWriters.main(new String[] {});
                      } catch (InterruptedException e) {
                        throw new RuntimeException(e);
                      }
                      return null;
                    }),
                false,
                false,
                -1),
            report,
            10,
            60,
            new RandomScheduler(),
            new ControlledRandomProvider(),
            true,
            false,
            true,
            false,
            false,
            false,
            NetworkDelegateType.PROACTIVE,
            SystemTimeDelegateType.MOCK,
            100_000L,
            true,
            false,
            true,
            false,
            false,
            false,
            TimelineCoverageType.NONE);
    assertNull(new TestRunner(config).run());
    return Files.readString(report.resolve("fray.log"));
  }

  @Test
  public void propertyOffChangesNothing() throws Throwable {
    System.clearProperty("fray.ga.config");
    assertFalse(runTwoWriters(tempDir.resolve("report")).contains("GA config"));
  }

  @Test
  public void propertyOnLoadsConfig() throws Throwable {
    Path config = tempDir.resolve("ga.json");
    Files.writeString(
        config,
        "{\"task\": {\"program\": {\"classpath\": \"cp\", \"main\": \"Main\"},"
            + " \"resources\": {\"wall_clock\": \"1m\", \"cores\": 1}}}");
    System.setProperty("fray.ga.config", config.toString());
    try {
      assertTrue(runTwoWriters(tempDir.resolve("report")).contains("GA config loaded"));
      assertNotNull(GaInstaller.INSTANCE.getSession());
    } finally {
      System.clearProperty("fray.ga.config");
    }
  }
}
