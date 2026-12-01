package org.pastalab.fray.test.ga;

/**
 * Two threads read and write a volatile counter without a lock; a check catches a lost update. With
 * [patched] set, the program is `LostUpdatePatched`: each update first appends to a log under the
 * log's lock.
 */
public class LostUpdate {
  public static boolean patched;
  static volatile int value;
  static boolean logged;
  static final Object LOG = new Object();
  static int lines;

  public static void main(String[] args) throws InterruptedException {
    logged = patched;
    value = 0;
    Thread a = new Thread(LostUpdate::add);
    Thread b = new Thread(LostUpdate::add);
    a.start();
    b.start();
    a.join();
    b.join();
    if (value != 2) {
      throw new AssertionError("lost update: " + value);
    }
  }

  static void add() {
    if (logged) {
      log();
    }
    value += 1;
  }

  static void log() {
    synchronized (LOG) {
      lines++;
    }
  }
}
