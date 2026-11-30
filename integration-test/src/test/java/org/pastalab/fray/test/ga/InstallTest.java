package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.scheduler.RandomScheduler;

public class InstallTest {
  @TempDir Path tempDir;

  @Test
  public void propertyOffChangesNothing() throws Exception {
    GaRun run =
        GaRun.run(
            tempDir, () -> TwoWriters.main(null), 10, new RandomScheduler(), null, false, null);
    assertNull(run.result);
    assertFalse(run.log.contains("GA config"));
  }

  @Test
  public void propertyOnLoadsConfig() throws Exception {
    GaRun run =
        GaRun.run(
            tempDir,
            () -> TwoWriters.main(null),
            10,
            new RandomScheduler(),
            GaRun.TASK,
            false,
            null);
    assertNull(run.result);
    assertTrue(run.log.contains("GA config loaded"));
  }
}
