package org.pastalab.fray.test.ga;

import java.util.concurrent.locks.ReentrantLock;

/** Three threads contend for two locks: one takes A, one takes A then B, one takes B. */
public class ThreeLocks {
  static volatile int value;

  public static void main(String[] args) {
    ReentrantLock a = new ReentrantLock();
    ReentrantLock b = new ReentrantLock();
    new Thread(() -> locked(a, null)).start();
    new Thread(() -> locked(a, b)).start();
    new Thread(() -> locked(b, null)).start();
  }

  static void locked(ReentrantLock first, ReentrantLock second) {
    first.lock();
    try {
      if (second != null) {
        second.lock();
      }
      value += 1;
      if (second != null) {
        second.unlock();
      }
    } finally {
      first.unlock();
    }
  }
}
