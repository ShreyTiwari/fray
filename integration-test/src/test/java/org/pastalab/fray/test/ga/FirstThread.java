package org.pastalab.fray.test.ga;

import java.util.List;
import org.pastalab.fray.core.ga.interp.DecisionView;
import org.pastalab.fray.core.ga.interp.GenomeView;
import org.pastalab.fray.core.ga.interp.Interpreter;
import org.pastalab.fray.core.ga.interp.ParamSpec;
import org.pastalab.fray.core.ga.trace.ThreadId;

/** Always picks the first pending thread. */
public class FirstThread implements Interpreter {
  public String getName() {
    return "first";
  }

  public List<ParamSpec> getParams() {
    return List.of();
  }

  public void begin(GenomeView genome) {}

  public ThreadId choose(DecisionView decision) {
    return decision.getPending().keySet().iterator().next();
  }
}
