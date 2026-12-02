package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.command.SystemTimeDelegateType;
import org.pastalab.fray.core.ga.GaInstaller;
import org.pastalab.fray.core.ga.RunDecoder;
import org.pastalab.fray.core.ga.engine.Engine;
import org.pastalab.fray.core.ga.engine.HallEntry;
import org.pastalab.fray.core.ga.engine.Individual;
import org.pastalab.fray.core.ga.trace.Outcome;
import org.pastalab.fray.core.scheduler.POSScheduler;

public class EngineTest {
  @TempDir Path tempDir;

  static final String COUNTER =
      "\"evaluators\": ["
          + "{\"name\": \"counter\", \"use\": \"coverage\", \"kind\": \"state\", \"key\": \"counter\","
          + " \"role\": \"objective\"},"
          + "{\"name\": \"hb\", \"use\": \"coverage\", \"kind\": \"hb_edge\", \"role\": \"measure\"}]";

  static String keys(String scheduler) {
    return GaRun.config(
        COUNTER
            + ", \"scheduler\": {\"seed\": 7, \"interpreter\": {\"name\": \"keys\"}"
            + (scheduler.isEmpty() ? "" : ", " + scheduler)
            + "}");
  }

  private static Engine engine() {
    return GaInstaller.INSTANCE.getSession().getEngine();
  }

  @Test
  public void campaignOnMiniCalculator() throws Exception {
    int[] largest = {0};
    int[] kept = {0};
    GaRun run =
        GaRun.run(
            tempDir,
            () -> MiniCalculator.main(null),
            3000,
            DecodeTest.engine(),
            keys(""),
            false,
            null,
            SystemTimeDelegateType.MOCK,
            trace -> {
              Engine e = engine();
              largest[0] = Math.max(largest[0], e.getPopulation().getMembers().size());
              int extra = e.getCampaign().kept() - e.getPopulation().getMembers().size();
              kept[0] = Math.max(kept[0], extra);
            });
    Engine engine = run.session.getEngine();
    assertTrue(largest[0] <= 500, "population reached " + largest[0]);
    assertEquals(0, kept[0], "extracts kept beyond the population");
    List<String> lines = Files.readAllLines(run.report.resolve("ga").resolve("diagnostics.jsonl"));
    assertEquals(30, lines.size());
    assertTrue(lines.get(29).contains("\"generation\":30"), lines.get(29));

    List<Individual> members = new ArrayList<>(engine.getPopulation().getMembers());
    Collections.shuffle(members, new Random(7));
    for (Individual x : members.subList(0, 20)) {
      Path file = Files.createTempFile(tempDir, "member", ".json");
      Files.writeString(file, x.getGenome().toJson());
      GaRun replay =
          GaRun.run(
              tempDir,
              () -> MiniCalculator.main(null),
              1,
              DecodeTest.engine(),
              keys("\"replay\": \"" + file + "\""),
              false,
              null);
      assertEquals(x.getRun().getResult(), replay.traces.get(0).getResult(), "run " + x.getRunId());
    }

    int ga = engine.getCampaign().features("counter");
    GaRun pos =
        GaRun.run(
            tempDir,
            () -> MiniCalculator.main(null),
            3000,
            new POSScheduler(),
            keys(""),
            false,
            null,
            SystemTimeDelegateType.MOCK,
            trace -> {});
    System.out.printf(
        "MiniCalculator, 3000 runs: distinct counter values GA %d, POS %d%n",
        ga, pos.session.getCampaign().features("counter"));
    System.out.println("last generation: " + lines.get(29));
  }

  @Test
  public void findsAndKeepsTheBug() throws Exception {
    GaRun campaign =
        GaRun.run(
            tempDir,
            () -> LostUpdate.main(null),
            400,
            DecodeTest.engine(),
            GaRun.config("\"scheduler\": {\"seed\": 3}"),
            false,
            null,
            SystemTimeDelegateType.MOCK,
            null,
            true);
    Engine engine = campaign.session.getEngine();
    assertEquals(1, engine.getHallOfFame().getEntries().size());
    HallEntry entry = engine.getHallOfFame().getEntries().values().iterator().next();
    Path saved = campaign.report.resolve("ga").resolve("hall_of_fame").resolve("0.json");
    assertTrue(Files.exists(saved));

    GaRun replay =
        GaRun.run(
            tempDir,
            () -> LostUpdate.main(null),
            1,
            DecodeTest.engine(),
            GaRun.config("\"scheduler\": {\"replay\": \"" + saved + "\"}"),
            false,
            null);
    assertEquals(new Outcome.Bug(entry.getSignature()), replay.traces.get(0).getOutcome());
    System.out.println(
        "hall of fame: "
            + entry.getSignature()
            + " in run "
            + entry.getRun()
            + " by "
            + entry.getInterpreter().getName());
  }

  @Test
  public void importedRunsAreNotReseedParents() throws Exception {
    int[] reseeds = {0};
    int[] pinnedParents = {0};
    GaRun run =
        GaRun.run(
            tempDir,
            () -> MiniCalculator.main(null),
            1000,
            DecodeTest.engine(),
            keys("\"population\": {\"size\": 100, \"generation\": 50}"),
            false,
            null,
            SystemTimeDelegateType.MOCK,
            trace -> {
              RunDecoder last = engine().getLastRun();
              if ("reseed".equals(last.getPlanned().getOperator())) {
                if (engine().getPopulation().getMembers().stream()
                    .anyMatch(Individual::getPinned)) {
                  reseeds[0]++;
                }
                if (last.getPlanned().getParents().stream().anyMatch(Individual::getPinned)) {
                  pinnedParents[0]++;
                }
              }
            });
    assertTrue(reseeds[0] > 0, "no reseed while an imported run was in the population");
    assertEquals(0, pinnedParents[0]);
  }
}
