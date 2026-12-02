package org.pastalab.fray.test.ga;

/**
 * A setter writes two volatile fields in turn; a checker thread reads both and asserts they are
 * equal. Before that, the setter updates a shared counter 30 times and the checker 10 times.
 */
public class CheckerBetweenWrites {
  static volatile int a;
  static volatile int b;
  static volatile int work;
  static final int SETTER_WORK = 30;
  static final int CHECKER_WORK = 10;

  public static void main(String[] args) throws InterruptedException {
    a = 0;
    b = 0;
    work = 0;
    Thread setter = new Thread(CheckerBetweenWrites::set);
    Thread checker = new Thread(CheckerBetweenWrites::check);
    setter.start();
    checker.start();
    setter.join();
    checker.join();
  }

  static void set() {
    for (int i = 0; i < SETTER_WORK; i++) {
      work++;
    }
    a = 1;
    b = 1;
  }

  static void check() {
    for (int i = 0; i < CHECKER_WORK; i++) {
      work++;
    }
    int x = a;
    int y = b;
    if (x != y) {
      throw new AssertionError("a = " + x + ", b = " + y);
    }
  }
}
