package io.pipelogiq.sdk.core.client;

/** Application log severity. */
public enum LogLevel {
  TRACE("Trace"),
  DEBUG("Debug"),
  INFORMATION("Information"),
  WARNING("Warning"),
  ERROR("Error"),
  CRITICAL("Critical"),
  NONE("None");
  private final String wireValue;

  LogLevel(String wireValue) {
    this.wireValue = wireValue;
  }

  public String wireValue() {
    return wireValue;
  }

  public static LogLevel fromWire(String value) {
    for (LogLevel level : values()) if (level.wireValue.equalsIgnoreCase(value)) return level;
    return null;
  }
}
