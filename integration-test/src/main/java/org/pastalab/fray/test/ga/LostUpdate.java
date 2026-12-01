package org.pastalab.fray.test.ga;

/** Two threads read and write a volatile counter without a lock; a check catches a lost update. */
public class LostUpdate {
  static volatile int value;

  public static void main(String[] args) throws InterruptedException {
    value = 0;
    Runnable add = () -> value += 1;
    Thread a = new Thread(add);
    Thread b = new Thread(add);
    a.start();
    b.start();
    a.join();
    b.join();
    if (value != 2) {
      throw new AssertionError("lost update: " + value);
    }
  }
}
