package io.pipelogiq.sdk.core.client;

/** CatchupPolicy values used by the public SDK. */
public enum CatchupPolicy {
  NONE("None"),
  ONE("One"),
  ALL("All");

  private final String wireValue;

  CatchupPolicy(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static CatchupPolicy fromWire(String value) {
    for (CatchupPolicy item : values()) if (item.wireValue.equalsIgnoreCase(value)) return item;
    return null;
  }
}
