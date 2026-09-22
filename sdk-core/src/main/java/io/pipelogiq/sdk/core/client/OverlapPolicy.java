package io.pipelogiq.sdk.core.client;

/** OverlapPolicy values used by the public SDK. */
public enum OverlapPolicy {
  SKIP("Skip"),
  QUEUE("Queue"),
  REPLACE("Replace"),
  ALLOW("Allow");

  private final String wireValue;

  OverlapPolicy(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static OverlapPolicy fromWire(String value) {
    for (OverlapPolicy item : values()) if (item.wireValue.equalsIgnoreCase(value)) return item;
    return null;
  }
}
