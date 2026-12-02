package org.pastalab.fray.test.ga;

/** Three workers each append to a synchronized log 100 times. */
public class ThreeLoggers {
  static final Object LOG = new Object();
  static int lines;

  public static void main(String[] args) throws InterruptedException {
    Thread[] workers = new Thread[3];
    for (int i = 0; i < 3; i++) {
      workers[i] = new Thread(ThreeLoggers::work);
      workers[i].start();
    }
    for (Thread t : workers) {
      t.join();
    }
  }

  static void work() {
    for (int i = 0; i < 100; i++) {
      log();
    }
  }

  static void log() {
    synchronized (LOG) {
      lines++;
    }
  }
}
