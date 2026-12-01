package org.pastalab.fray.core.ga.eval

import java.nio.file.Files
import javax.tools.ToolProvider
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import org.pastalab.fray.core.ga.config.GaConfigLoader
import org.pastalab.fray.core.ga.genome.DrawKey
import org.pastalab.fray.core.ga.genome.DrawSource
import org.pastalab.fray.core.ga.genome.Genome
import org.pastalab.fray.core.ga.genome.GenomeReader
import org.pastalab.fray.core.ga.genome.Scope
import org.pastalab.fray.core.ga.interp.DecisionView
import org.pastalab.fray.core.ga.interp.buildInterpreter
import org.pastalab.fray.core.ga.trace.Event
import org.pastalab.fray.core.ga.trace.EventId
import org.pastalab.fray.core.ga.trace.Op
import org.pastalab.fray.core.ga.trace.Outcome
import org.pastalab.fray.core.ga.trace.RunTrace
import org.pastalab.fray.core.ga.trace.Site
import org.pastalab.fray.core.ga.trace.ThreadId

class PluginTest {
  @Test
  fun javaEvaluatorLoads() {
    val dir = Files.createTempDirectory("plugin")
    val source = dir.resolve("EventCount.java")
    source.writeText(
        """
        import java.util.Map;
        import java.util.Set;
        import org.pastalab.fray.core.ga.eval.*;
        import org.pastalab.fray.core.ga.trace.RunTrace;

        public class EventCount implements Evaluator {
          public String getName() { return "events"; }
          public Set<Need> getNeeds() { return Set.of(Need.EVENTS); }
          public Extracted extract(RunTrace trace) {
            return new Extracted(Map.of(), Map.of(), Map.of(), Map.of("count", (double) trace.getEvents().size()));
          }
          public Map<String, Double> score(Extracted run, CampaignView campaign) {
            return Map.of("count", run.getValues().get("count"));
          }
        }
        """
            .trimIndent()
    )
    val compiled =
        ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                null,
                null,
                "-cp",
                System.getProperty("java.class.path"),
                "-d",
                "$dir",
                "$source",
            )
    assertEquals(0, compiled)

    val config = Files.createTempFile("ga", ".json")
    config.writeText(
        """{"task": {"program": {"classpath": "cp", "main": "Main"}, "resources": {"wall_clock": "1m", "cores": 1}},
            "plugins": ["$dir"], "evaluators": [{"name": "mine", "class": "EventCount", "role": "measure"}]}"""
    )
    val evaluators = buildEvaluators(GaConfigLoader.load(config))
    val event = Event(0, EventId(ThreadId("r", "main"), Site("m"), Op.READ, null, 0))
    val run =
        RunTrace(
            emptyList(),
            listOf(event, event, event),
            emptyList(),
            emptyList(),
            null,
            Outcome.Pass,
        )
    assertEquals(3.0, Campaign(evaluators).add(run).scores["mine.count"])
  }

  @Test
  fun finalWritesInterpreterLoads() {
    val dir = Files.createTempDirectory("plugin")
    val source = dir.resolve("FinalWrites.java")
    source.writeText(
        """
        import java.util.List;
        import java.util.Map;
        import org.pastalab.fray.core.ga.genome.DrawKey;
        import org.pastalab.fray.core.ga.interp.*;
        import org.pastalab.fray.core.ga.trace.*;

        /** Section 2.4: genes only for the order of final chunk writes; POS for the rest. */
        public class FinalWrites implements Interpreter {
          private final PosInterpreter pos = new PosInterpreter();
          private GenomeView genome;
          public String getName() { return "final-writes"; }
          public List<ParamSpec> getParams() { return List.of(); }
          public void begin(GenomeView genome) { this.genome = genome; pos.begin(genome); }
          public ThreadId choose(DecisionView decision) {
            ThreadId best = null;
            double bestDraw = 2;
            int finals = 0;
            for (Map.Entry<ThreadId, Event> e : decision.getPending().entrySet()) {
              if (e.getValue().getId().getSite().getMethod().equals("com.example.ChunkWriter.writeLast")) {
                finals++;
                double d = genome.draw(new DrawKey.Event(e.getValue().getId(), 0));
                if (d < bestDraw) { bestDraw = d; best = e.getKey(); }
              }
            }
            return finals >= 2 ? best : pos.choose(decision);
          }
        }
        """
            .trimIndent()
    )
    val compiled =
        ToolProvider.getSystemJavaCompiler()
            .run(
                null,
                null,
                null,
                "-cp",
                System.getProperty("java.class.path"),
                "-d",
                "$dir",
                "$source",
            )
    assertEquals(0, compiled)

    val config = Files.createTempFile("ga", ".json")
    config.writeText(
        """{"task": {"program": {"classpath": "cp", "main": "Main"}, "resources": {"wall_clock": "1m", "cores": 1}},
            "plugins": ["$dir"], "scheduler": {"interpreter": {"class": "FinalWrites"}}}"""
    )
    val interpreter = buildInterpreter(GaConfigLoader.load(config))
    assertEquals("final-writes", interpreter.name)

    fun pending(thread: String, method: String) =
        ThreadId(thread, thread) to
            Event(0, EventId(ThreadId(thread, thread), Site(method), Op.WRITE, null, 0))
    val genome = Genome(sources = listOf(DrawSource(Scope.All, 3)))
    interpreter.begin(GenomeReader(genome, emptyMap()))
    val view =
        DecisionView(
            0,
            mapOf(
                pending("r.0", "com.example.ChunkWriter.writeLast"),
                pending("r.1", "com.example.ChunkWriter.writeLast"),
                pending("r.2", "com.example.ChunkWriter.write"),
            ),
            null,
        )
    val expected =
        view.pending
            .filterValues { it.id.site.method.endsWith("writeLast") }
            .minBy { (_, e) -> genome.draw(DrawKey.Event(e.id)) }
            .key
    assertEquals(expected, interpreter.choose(view))
  }
}
