package io.pipelogiq.sdk.core.client;

/** ScheduleStatus values used by the public SDK. */
public enum ScheduleStatus {
  ACTIVE("Active"),
  PAUSED("Paused"),
  ARCHIVED("Archived"),
  UNKNOWN("Unknown");

  private final String wireValue;

  ScheduleStatus(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static ScheduleStatus fromWire(String value) {
    for (ScheduleStatus item : values()) if (item.wireValue.equalsIgnoreCase(value)) return item;
    return UNKNOWN;
  }
}
