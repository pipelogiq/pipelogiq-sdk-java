package io.pipelogiq.sdk.core.client;

/** PipelineStatus values used by the public SDK. */
public enum PipelineStatus {
  NOT_STARTED("NotStarted"),
  PENDING("Pending"),
  RUNNING("Running"),
  PAUSED("Paused"),
  COMPLETED("Completed"),
  FAILED("Failed"),
  CANCELLED("Cancelled"),
  UNKNOWN("Unknown");

  private final String wireValue;

  PipelineStatus(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static PipelineStatus fromWire(String value) {
    if ("Canceled".equalsIgnoreCase(value)) return CANCELLED;
    for (PipelineStatus item : values()) if (item.wireValue.equalsIgnoreCase(value)) return item;
    return UNKNOWN;
  }

  public boolean isTerminal() {
    return this == COMPLETED || this == FAILED || this == CANCELLED;
  }
}
