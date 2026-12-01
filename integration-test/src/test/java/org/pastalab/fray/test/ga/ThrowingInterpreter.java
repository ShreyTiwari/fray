package org.pastalab.fray.test.ga;

import java.util.List;
import org.pastalab.fray.core.ga.interp.DecisionView;
import org.pastalab.fray.core.ga.interp.GenomeView;
import org.pastalab.fray.core.ga.interp.Interpreter;
import org.pastalab.fray.core.ga.interp.ParamSpec;
import org.pastalab.fray.core.ga.trace.ThreadId;

/** Picks the first pending thread, and throws at the third decision of every run. */
public class ThrowingInterpreter implements Interpreter {
  private int decisions;

  public String getName() {
    return "throwing";
  }

  public List<ParamSpec> getParams() {
    return List.of();
  }

  public void begin(GenomeView genome) {
    decisions = 0;
  }

  public ThreadId choose(DecisionView decision) {
    if (++decisions == 3) {
      throw new IllegalStateException("third decision");
    }
    return decision.getPending().keySet().iterator().next();
  }
}
