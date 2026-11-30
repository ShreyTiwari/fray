package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.ga.eval.Campaign;
import org.pastalab.fray.core.ga.eval.FeatureStatus;
import org.pastalab.fray.core.scheduler.RandomScheduler;

public class CampaignIntegrationTest {
  @TempDir Path tempDir;

  @Test
  public void hbEdgeSaturatesOnMiniCalculator() throws Exception {
    GaRun run =
        GaRun.run(
            tempDir,
            () -> MiniCalculator.main(null),
            300,
            new RandomScheduler(),
            GaRun.TASK,
            false,
            null);
    Campaign campaign = run.session.getCampaign();
    assertEquals(FeatureStatus.SATURATED, campaign.status("hb"));
    assertTrue(campaign.features("hb") <= 30, "hb_edge features: " + campaign.features("hb"));
  }
}
