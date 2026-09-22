package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.function.Function;
import java.util.stream.StreamSupport;

/** Immutable server response. raw() is a defensive copy for optional, newer server fields. */
public abstract class ApiResponse {
  protected final ObjectNode data;

  protected ApiResponse(JsonNode value) {
    if (!(value instanceof ObjectNode object))
      throw new IllegalArgumentException("Expected an object response");
    data = object.deepCopy();
  }

  public final ObjectNode raw() {
    return data.deepCopy();
  }

  protected final String text(String key) {
    JsonNode value = data.get(key);
    return value == null || value.isNull() ? null : value.asText();
  }

  protected final long requiredId(String key) {
    JsonNode value = data.get(key);
    if (value == null
        || !value.isIntegralNumber()
        || !value.canConvertToLong()
        || value.longValue() <= 0)
      throw new IllegalArgumentException("Response is missing a positive " + key);
    return value.longValue();
  }

  protected final Long number(String key) {
    JsonNode value = data.get(key);
    if (value == null || value.isNull()) return null;
    if (!value.isIntegralNumber() || !value.canConvertToLong())
      throw new IllegalArgumentException("Invalid response field: " + key);
    return value.longValue();
  }

  protected final Integer integer(String key) {
    Long value = number(key);
    return value == null ? null : Math.toIntExact(value);
  }

  protected final Boolean bool(String key) {
    JsonNode value = data.get(key);
    if (value == null || value.isNull()) return null;
    if (!value.isBoolean()) throw new IllegalArgumentException("Invalid response field: " + key);
    return value.booleanValue();
  }

  protected final Instant instant(String key) {
    String value = text(key);
    return value == null ? null : OffsetDateTime.parse(value).toInstant();
  }

  protected final <T> List<T> list(String key, Function<JsonNode, T> decode) {
    JsonNode value = data.get(key);
    if (value == null || value.isNull()) return List.of();
    if (!value.isArray()) throw new IllegalArgumentException("Invalid response field: " + key);
    return StreamSupport.stream(value.spliterator(), false).map(decode).toList();
  }
}
