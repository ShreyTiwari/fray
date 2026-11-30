package org.pastalab.fray.core.ga.eval

import java.nio.file.Files
import javax.tools.ToolProvider
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import org.pastalab.fray.core.ga.config.GaConfigLoader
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
}
