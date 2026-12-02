package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Parallel campaigns through `bin/fray-ga`, one Fray process each (design §1.6). Runs core's shadow
 * jar, so `:core:shadowJar` must be current.
 */
public class ParallelTest {
  @TempDir Path tempDir;

  static final Path FRAY_GA = Path.of("..", "bin", "fray-ga").toAbsolutePath().normalize();

  private String config(String name, int runs, int cores, String parallel) throws Exception {
    Path file = tempDir.resolve(name + ".json");
    String classpath =
        Path.of(MiniCalculator.class.getProtectionDomain().getCodeSource().getLocation().toURI())
            .toString();
    Files.writeString(
        file,
        "{\"task\": {\"program\": {\"classpath\": \""
            + classpath
            + "\", \"main\": \""
            + MiniCalculator.class.getName()
            + "\"}, \"resources\": {\"wall_clock\": \"300s\", \"cores\": "
            + cores
            + ", \"runs\": "
            + runs
            + "}}, "
            + EngineTest.COUNTER
            + ", \"scheduler\": {\"seed\": 7, \"parallel\": "
            + parallel
            + "}}");
    return file.toString();
  }

  private Process start(String config, Path out) throws Exception {
    return new ProcessBuilder(FRAY_GA.toString(), "run", config, "-o", out.toString())
        .redirectErrorStream(true)
        .start();
  }

  private static String lastLine(Path file) throws Exception {
    List<String> lines = Files.readAllLines(file);
    return lines.get(lines.size() - 1);
  }

  private static long counter(String json) {
    Matcher m = Pattern.compile("\"counter\": ?\\{\"features\": ?(\\d+)").matcher(json);
    assertTrue(m.find(), json);
    return Long.parseLong(m.group(1));
  }

  @Test
  public void fourCampaignsMergeTheirFeatures() throws Exception {
    Path out = tempDir.resolve("four");
    Process p = start(config("four", 500, 4, "[{\"count\": 4}]"), out);
    String output = new String(p.getInputStream().readAllBytes());
    assertEquals(0, p.waitFor(), output);
    String merged = lastLine(out.resolve("ga").resolve("diagnostics.jsonl"));
    assertTrue(merged.contains("\"dead\": []"), merged);
    long union = counter(merged);
    long largest = 0;
    for (int i = 0; i < 4; i++) {
      String own =
          lastLine(out.resolve("campaign-" + i).resolve("ga").resolve("diagnostics.jsonl"));
      largest = Math.max(largest, counter(own));
    }
    // Own seeds: the campaigns differ, so together they find more than any one.
    assertTrue(union > largest, "union " + union + ", largest " + largest);
    System.out.println("four parallel campaigns of 500 runs: " + merged);
  }

  @Test
  public void eachCampaignTakesItsOwnSettings() throws Exception {
    Path out = tempDir.resolve("mixed");
    Process p =
        start(
            config(
                "mixed",
                200,
                2,
                "[{\"count\": 1}, {\"count\": 1, \"interpreter\": {\"name\": \"pos\"}}]"),
            out);
    String output = new String(p.getInputStream().readAllBytes());
    assertEquals(0, p.waitFor(), output);
    for (String[] c : new String[][] {{"0", "keys"}, {"1", "pos"}}) {
      String line =
          lastLine(out.resolve("campaign-" + c[0]).resolve("ga").resolve("diagnostics.jsonl"));
      assertTrue(
          line.contains("\"interpreter\":\"" + c[1] + "\""), "campaign " + c[0] + ": " + line);
    }
  }

  private static ProcessHandle campaign(Process launcher, int i) {
    Optional<ProcessHandle> found =
        launcher
            .descendants()
            .filter(
                h ->
                    h.info()
                        .arguments()
                        .map(a -> List.of(a).contains("-Dfray.ga.parallel=" + i))
                        .orElse(false))
            .findFirst();
    assertTrue(found.isPresent(), "campaign " + i + "'s process not found");
    return found.get();
  }

  /** Campaign 1 is stopped and campaign 2 killed outright; campaign 0 finishes. */
  @Test
  public void deadCampaignsAreNamed() throws Exception {
    Path out = tempDir.resolve("dies");
    Process launcher = start(config("dies", 3000, 3, "[{\"count\": 3}]"), out);
    long deadline = System.currentTimeMillis() + 120_000;
    Path one = out.resolve("campaign-1").resolve("ga").resolve("diagnostics.jsonl");
    Path two = out.resolve("campaign-2").resolve("ga").resolve("diagnostics.jsonl");
    while (!(Files.exists(one) && Files.exists(two)) && System.currentTimeMillis() < deadline) {
      Thread.sleep(100);
    }
    assertTrue(Files.exists(one) && Files.exists(two), "campaigns 1 and 2 never started");
    campaign(launcher, 1).destroy();
    campaign(launcher, 2).destroyForcibly();
    String output = new String(launcher.getInputStream().readAllBytes());
    assertEquals(1, launcher.waitFor(), output);
    assertTrue(output.contains("campaign 1 died") && output.contains("campaign 2 died"), output);
    String merged = lastLine(out.resolve("ga").resolve("diagnostics.jsonl"));
    assertTrue(merged.contains("\"dead\": [1, 2]"), merged);
    assertTrue(Files.exists(out.resolve("campaign-0").resolve("ga").resolve("final.json")));
  }
}
