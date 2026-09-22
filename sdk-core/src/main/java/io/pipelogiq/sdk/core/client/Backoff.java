package io.pipelogiq.sdk.core.client;

/** Backoff values used by the public SDK. */
public enum Backoff {
  FIXED("fixed"),
  LINEAR("linear"),
  EXPONENTIAL("exponential");

  private final String wireValue;

  Backoff(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static Backoff fromWire(String value) {
    for (Backoff item : values()) if (item.wireValue.equalsIgnoreCase(value)) return item;
    return null;
  }
}
