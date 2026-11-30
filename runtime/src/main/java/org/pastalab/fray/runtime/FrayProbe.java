package org.pastalab.fray.runtime;

/** Lets a program report state to Fray. Never a scheduling point; does nothing outside Fray. */
public final class FrayProbe {
  public interface Sink {
    void observe(String key, long value);

    void observe(String key, String value);

    void waypoint(String name);

    void result(Object value);
  }

  public static volatile Sink sink;

  private FrayProbe() {}

  public static void observe(String key, long value) {
    Sink s = sink;
    if (s == null) return;
    Runtime.onSkipPrimitive("FrayProbe");
    try {
      s.observe(key, value);
    } finally {
      Runtime.onSkipPrimitiveDone("FrayProbe");
    }
  }

  public static void observe(String key, String value) {
    Sink s = sink;
    if (s == null) return;
    Runtime.onSkipPrimitive("FrayProbe");
    try {
      s.observe(key, value);
    } finally {
      Runtime.onSkipPrimitiveDone("FrayProbe");
    }
  }

  public static void waypoint(String name) {
    Sink s = sink;
    if (s == null) return;
    Runtime.onSkipPrimitive("FrayProbe");
    try {
      s.waypoint(name);
    } finally {
      Runtime.onSkipPrimitiveDone("FrayProbe");
    }
  }

  public static void result(Object value) {
    Sink s = sink;
    if (s == null) return;
    Runtime.onSkipPrimitive("FrayProbe");
    try {
      s.result(value);
    } finally {
      Runtime.onSkipPrimitiveDone("FrayProbe");
    }
  }
}
