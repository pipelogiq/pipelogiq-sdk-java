package io.pipelogiq.sdk.core.client;

/** ScheduleKind values used by the public SDK. */
public enum ScheduleKind {
  CRON("Cron"),
  INTERVAL("Interval"),
  ONCE("Once"),
  UNKNOWN("Unknown");

  private final String wireValue;

  ScheduleKind(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static ScheduleKind fromWire(String value) {
    for (ScheduleKind item : values()) if (item.wireValue.equalsIgnoreCase(value)) return item;
    return UNKNOWN;
  }
}
