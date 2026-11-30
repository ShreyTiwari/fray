package org.pastalab.fray.test.ga;

import java.util.concurrent.locks.ReentrantLock;

public class TwoWriters {
  static volatile int value;

  public static void main(String[] args) {
    ReentrantLock lock = new ReentrantLock();
    Runnable writer =
        () -> {
          lock.lock();
          try {
            value += 1;
          } finally {
            lock.unlock();
          }
        };
    new Thread(writer).start();
    new Thread(writer).start();
  }
}
