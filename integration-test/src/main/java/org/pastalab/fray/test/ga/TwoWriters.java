package org.pastalab.fray.test.ga;

import java.util.concurrent.locks.ReentrantLock;

public class TwoWriters {
  static volatile int value;

  public static void main(String[] args) throws InterruptedException {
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
    Thread a = new Thread(writer);
    Thread b = new Thread(writer);
    a.start();
    b.start();
    a.join();
    b.join();
  }
}
