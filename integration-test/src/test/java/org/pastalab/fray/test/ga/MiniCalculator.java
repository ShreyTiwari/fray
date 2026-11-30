package org.pastalab.fray.test.ga;

import java.util.ArrayList;
import java.util.List;
import org.pastalab.fray.runtime.FrayProbe;

/** The Calculator benchmark with 20 operations per thread, reporting its counter through probes. */
public class MiniCalculator {
  enum Op {
    ADD('A'),
    SUBTRACT('S'),
    MULTIPLY('M'),
    DIVIDE('D'),
    RESET('R');

    final char symbol;

    Op(char symbol) {
      this.symbol = symbol;
    }
  }

  static final int MESSAGES = 20;
  private int value = 0;
  private final StringBuilder history = new StringBuilder();

  synchronized void apply(Op op) {
    switch (op) {
      case ADD -> value++;
      case SUBTRACT -> value--;
      case MULTIPLY -> value *= 2;
      case DIVIDE -> value /= 2;
      case RESET -> value = 0;
    }
    if (value > 5000 || value < -5000) {
      value = 0;
    }
    history.append(op.symbol);
    FrayProbe.observe("counter", value);
  }

  public static void main(String[] args) throws InterruptedException {
    MiniCalculator calculator = new MiniCalculator();
    List<Thread> workers = new ArrayList<>();
    for (Op op : Op.values()) {
      workers.add(
          new Thread(
              () -> {
                for (int i = 0; i < MESSAGES; i++) {
                  calculator.apply(op);
                }
              },
              op.name()));
    }
    for (Thread worker : workers) {
      worker.start();
    }
    for (Thread worker : workers) {
      worker.join();
    }
    FrayProbe.result(calculator.history.toString());
  }

  /** The counter's value after each operation of a history. */
  static List<Long> replay(String history) {
    long value = 0;
    List<Long> values = new ArrayList<>();
    for (char c : history.toCharArray()) {
      switch (c) {
        case 'A' -> value++;
        case 'S' -> value--;
        case 'M' -> value *= 2;
        case 'D' -> value /= 2;
        default -> value = 0;
      }
      if (value > 5000 || value < -5000) {
        value = 0;
      }
      values.add(value);
    }
    return values;
  }
}
