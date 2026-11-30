package org.pastalab.fray.test.ga;

public class PlainCounter {
  int value;

  void increment() {
    value++;
  }

  public static void main(String[] args) throws InterruptedException {
    PlainCounter counter = new PlainCounter();
    Thread a = new Thread(counter::increment);
    Thread b = new Thread(counter::increment);
    a.start();
    b.start();
    a.join();
    b.join();
    if (counter.value != 2) {
      throw new AssertionError("lost update: " + counter.value);
    }
  }
}
