package io.pipelogiq.sdk.core.client;

/** StageStatus values used by the public SDK. */
public enum StageStatus {
  NOT_STARTED("NotStarted"),
  PENDING("Pending"),
  RUNNING("Running"),
  RETRY_SCHEDULED("RetryScheduled"),
  THROTTLED("Throttled"),
  WAITING_FOR_APPROVAL("WaitingForApproval"),
  COMPLETED("Completed"),
  FAILED("Failed"),
  SKIPPED("Skipped"),
  UNKNOWN("Unknown");

  private final String wireValue;

  StageStatus(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static StageStatus fromWire(String value) {
    for (StageStatus item : values()) if (item.wireValue.equalsIgnoreCase(value)) return item;
    return UNKNOWN;
  }

  public boolean isTerminal() {
    return this == COMPLETED || this == FAILED || this == SKIPPED;
  }
}
