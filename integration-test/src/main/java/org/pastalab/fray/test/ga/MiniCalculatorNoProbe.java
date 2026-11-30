package org.pastalab.fray.test.ga;

import java.util.ArrayList;
import java.util.List;

/**
 * The Calculator benchmark with 20 operations per thread and no probes; keeps each run's history.
 */
public class MiniCalculatorNoProbe {
  public static final List<String> histories = new ArrayList<>();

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
  }

  public static void main(String[] args) throws InterruptedException {
    MiniCalculatorNoProbe calculator = new MiniCalculatorNoProbe();
    List<Thread> workers = new ArrayList<>();
    for (Op op : Op.values()) {
      workers.add(
          new Thread(
              () -> {
                for (int i = 0; i < 20; i++) {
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
    histories.add(calculator.history.toString());
  }
}
