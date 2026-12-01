package org.pastalab.fray.test.ga;

import org.pastalab.fray.runtime.FrayProbe;

/**
 * Two workers wait on a monitor until main sets a flag. Fray decides each spurious wake-up from its
 * own randomness, so the result, each worker's number of wake-ups, depends on it.
 */
public class SpuriousWakeups {
  static volatile boolean go;

  public static void main(String[] args) throws InterruptedException {
    go = false;
    Object monitor = new Object();
    int[] wakeups = new int[2];
    Thread[] workers = new Thread[2];
    for (int i = 0; i < 2; i++) {
      int me = i;
      workers[i] =
          new Thread(
              () -> {
                synchronized (monitor) {
                  while (!go) {
                    try {
                      monitor.wait();
                    } catch (InterruptedException e) {
                      return;
                    }
                    wakeups[me]++;
                  }
                }
              });
      workers[i].start();
    }
    synchronized (monitor) {
      go = true;
      monitor.notifyAll();
    }
    for (Thread t : workers) {
      t.join();
    }
    FrayProbe.result(wakeups[0] + "," + wakeups[1]);
  }
}
