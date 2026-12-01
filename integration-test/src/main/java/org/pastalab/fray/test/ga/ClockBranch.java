package org.pastalab.fray.test.ga;

import java.util.concurrent.locks.ReentrantLock;

/** Each worker takes a lock a number of times read from the clock. */
public class ClockBranch {
  static volatile int value;

  public static void main(String[] args) {
    ReentrantLock lock = new ReentrantLock();
    Runnable worker =
        () -> {
          long times = 1 + Math.floorMod(System.nanoTime(), 101);
          for (long i = 0; i < times; i++) {
            lock.lock();
            try {
              value += 1;
            } finally {
              lock.unlock();
            }
          }
        };
    new Thread(worker).start();
    new Thread(worker).start();
  }
}
