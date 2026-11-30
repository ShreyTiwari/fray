package org.pastalab.fray.test.ga;

public class Yielder {
  static volatile int value;

  public static void main(String[] args) {
    Runnable worker =
        () -> {
          Thread.yield();
          value = 1;
        };
    new Thread(worker).start();
    new Thread(worker).start();
  }
}
