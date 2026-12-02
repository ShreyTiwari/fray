package org.pastalab.fray.test.ga;

/** Two workers each append to a synchronized log 20 times, then update a counter without a lock. */
public class NoisyLogger {
  static volatile int value;
  static final Object LOG = new Object();
  static int lines;

  public static void main(String[] args) throws InterruptedException {
    value = 0;
    Thread a = new Thread(NoisyLogger::work);
    Thread b = new Thread(NoisyLogger::work);
    a.start();
    b.start();
    a.join();
    b.join();
    if (value != 2) {
      throw new AssertionError("lost update: " + value);
    }
  }

  static void work() {
    for (int i = 0; i < 20; i++) {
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
