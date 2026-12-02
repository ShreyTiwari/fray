package org.pastalab.fray.test.ga;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.pastalab.fray.core.ga.trace.ProbeSinkKt;

/**
 * Islands through `bin/fray-ga`, one Fray process each (D13). Runs core's shadow jar, so
 * `:core:shadowJar` must be current.
 */
public class IslandTest {
  @TempDir Path tempDir;

  static final Path FRAY_GA = Path.of("..", "bin", "fray-ga").toAbsolutePath().normalize();

  private static String classpath() throws Exception {
    return Path.of(MiniCalculator.class.getProtectionDomain().getCodeSource().getLocation().toURI())
        .toString();
  }

  private String config(String name, int runs, int cores, String scheduler, String jvm)
      throws Exception {
    Path file = tempDir.resolve(name + ".json");
    Files.writeString(
        file,
        "{\"task\": {\"program\": {\"classpath\": \""
            + classpath()
            + "\", \"main\": \""
            + MiniCalculator.class.getName()
            + "\", \"jvm\": ["
            + jvm
            + "]}, \"resources\": {\"wall_clock\": \"300s\", \"cores\": "
            + cores
            + ", \"runs\": "
            + runs
            + "}}, "
            + EngineTest.COUNTER.replace(
                "\"role\": \"measure\"}]",
                "\"role\": \"measure\"},"
                    + " {\"name\": \"hbclass\", \"use\": \"coverage\", \"kind\": \"hb_class\","
                    + " \"role\": \"measure\"}]")
            + ", \"scheduler\": {\"seed\": 7, "
            + scheduler
            + "}}");
    return file.toString();
  }

  private record Launched(int exit, String output, Path dir) {}

  private Launched launch(String config, String name) throws Exception {
    Path out = tempDir.resolve(name);
    Process p =
        new ProcessBuilder(FRAY_GA.toString(), "run", config, "-o", out.toString())
            .redirectErrorStream(true)
            .start();
    String output = new String(p.getInputStream().readAllBytes());
    return new Launched(p.waitFor(), output, out);
  }

  private static String lastLine(Path file) throws Exception {
    List<String> lines = Files.readAllLines(file);
    return lines.get(lines.size() - 1);
  }

  private static long number(String json, String key) {
    Matcher m = Pattern.compile("\"" + key + "\": ?(-?\\d+)").matcher(json);
    assertTrue(m.find(), key + " in " + json);
    return Long.parseLong(m.group(1));
  }

  private static Path sync(Path campaign, int island, String file) {
    return campaign.resolve("sync").resolve("island-" + island).resolve(file);
  }

  /** The counter evaluator's distinct values in a campaign's last diagnostics line. */
  private static long counterFeatures(String line) {
    Matcher m = Pattern.compile("\"counter\": ?\\{\"features\": ?(\\d+)").matcher(line);
    assertTrue(m.find(), line);
    return Long.parseLong(m.group(1));
  }

  @Test
  public void fourIslands() throws Exception {
    Launched four = launch(config("four", 2000, 4, "\"islands\": [{\"count\": 4}]", ""), "four");
    assertEquals(0, four.exit(), four.output());
    String merged = lastLine(four.dir().resolve("ga").resolve("diagnostics.jsonl"));
    assertTrue(merged.contains("\"islands\""), merged);
    assertTrue(merged.contains("\"dead\": []"), merged);
    long sent = number(merged, "sent");
    long taken = number(merged, "taken");
    long pending = number(merged, "pending");
    assertTrue(sent > 0, merged);
    assertEquals(sent, taken + pending, merged);

    // A member of each island replays, in a fresh process, to the result stored with it.
    for (int i = 0; i < 4; i++) {
      String state = Files.readString(sync(four.dir(), i, "state.json"));
      Matcher result = Pattern.compile("\"sample_result\": ?\"([^\"]*)\"").matcher(state);
      assertTrue(result.find(), state);
      String replay =
          config(
              "replay" + i,
              3,
              1,
              "\"replay\": \"" + sync(four.dir(), i, "sample.json") + "\"",
              "\"-Dfray.ga.dumpTraces=3\"");
      Launched run = launch(replay, "replay" + i);
      List<String> traces = Files.readAllLines(run.dir().resolve("ga").resolve("traces.jsonl"));
      long expected = ProbeSinkKt.fnv1a(result.group(1));
      String last = traces.get(traces.size() - 1);
      assertTrue(
          last.contains("\"key\":\"result\",\"value\":" + expected),
          "island " + i + ": " + last.substring(Math.max(0, last.length() - 300)));
    }

    Launched one = launch(config("one", 8000, 1, "\"islands\": [{\"count\": 1}]", ""), "one");
    assertEquals(0, one.exit(), one.output());
    String single = lastLine(one.dir().resolve("ga").resolve("diagnostics.jsonl"));
    System.out.printf(
        "MiniCalculator, 8000 runs: distinct counter values, four islands %d, one island %d;"
            + " migrants sent %d, taken %d, pending %d%n",
        counterFeatures(merged), counterFeatures(single), sent, taken, pending);
    System.out.println("four islands: " + merged);
  }

  @Test
  public void mixedInterpreters() throws Exception {
    Launched run =
        launch(
            config(
                "mixed",
                1000,
                4,
                "\"islands\": [{\"count\": 3}, {\"count\": 1, \"interpreter\": {\"name\": \"pos\"}}]",
                ""),
            "mixed");
    assertEquals(0, run.exit(), run.output());
    String pos = Files.readString(sync(run.dir(), 3, "state.json"));
    assertTrue(pos.contains("\"group\":[3]"), pos);
    assertEquals(0, number(pos, "sent"), pos);
    assertEquals(0, number(pos, "taken"), pos);
    long keysSent = 0;
    for (int i = 0; i < 3; i++) {
      String keys = Files.readString(sync(run.dir(), i, "state.json"));
      assertTrue(keys.contains("\"group\":[0,1,2]"), keys);
      assertFalse(keys.contains("\"3\":"), "island " + i + " sent to the pos island: " + keys);
      keysSent += number(keys, "sent");
    }
    assertTrue(keysSent > 0, "the keys islands exchanged nothing");
  }

  private static ProcessHandle island(Process launcher, int i) {
    Optional<ProcessHandle> found =
        launcher
            .descendants()
            .filter(
                h ->
                    h.info()
                        .arguments()
                        .map(a -> List.of(a).contains("-Dfray.ga.island=" + i))
                        .orElse(false))
            .findFirst();
    assertTrue(found.isPresent(), "island " + i + "'s process not found");
    return found.get();
  }

  /**
   * Island 1 is stopped (its shutdown hook still writes its state) and island 2 killed outright,
   * once both have synced; island 0 finishes.
   */
  @Test
  public void oneIslandDies() throws Exception {
    Path out = tempDir.resolve("dies");
    Process launcher =
        new ProcessBuilder(
                FRAY_GA.toString(),
                "run",
                config("dies", 3000, 3, "\"islands\": [{\"count\": 3}]", ""),
                "-o",
                out.toString())
            .redirectErrorStream(true)
            .start();
    long deadline = System.currentTimeMillis() + 120_000;
    while (!(Files.exists(sync(out, 1, "counts.json")) && Files.exists(sync(out, 2, "counts.json")))
        && System.currentTimeMillis() < deadline) {
      Thread.sleep(100);
    }
    assertTrue(Files.exists(sync(out, 2, "counts.json")), "islands 1 and 2 never synced");
    island(launcher, 1).destroy();
    island(launcher, 2).destroyForcibly();
    String output = new String(launcher.getInputStream().readAllBytes());
    assertEquals(1, launcher.waitFor(), output);
    assertTrue(output.contains("island 1 died") && output.contains("island 2 died"), output);
    String merged = lastLine(out.resolve("ga").resolve("diagnostics.jsonl"));
    assertTrue(merged.contains("\"dead\": [1, 2]"), merged);
    assertTrue(Files.exists(sync(out, 0, "state.json")), "island 0 did not finish");
  }
}
