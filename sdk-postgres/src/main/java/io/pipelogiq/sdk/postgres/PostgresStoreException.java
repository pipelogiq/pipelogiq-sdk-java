package io.pipelogiq.sdk.postgres;

/** A JDBC failure while reading or writing an agent store. */
public final class PostgresStoreException extends RuntimeException {
  public PostgresStoreException(String operation, java.sql.SQLException cause) {
    super(
        "PostgreSQL agent store could not " + operation + " (SQLState " + cause.getSQLState() + ")",
        cause);
  }
}
