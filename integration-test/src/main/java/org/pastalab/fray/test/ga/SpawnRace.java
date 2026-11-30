package org.pastalab.fray.test.ga;

public class SpawnRace {
  static volatile int value;

  public static void main(String[] args) {
    new Thread(SpawnRace::parent, "A").start();
    new Thread(SpawnRace::parent, "B").start();
  }

  static void parent() {
    new Thread(() -> value = 1, Thread.currentThread().getName() + "-child").start();
    value = 1;
  }
}
