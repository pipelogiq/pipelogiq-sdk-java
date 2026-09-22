package io.pipelogiq.sdk.core.execution;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.TraceContext;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Execution-local context. Mutations are returned as patches, never a stale whole snapshot. */
public final class StageContext {
  private final ObjectNode dispatch;
  private final Map<String, Object> values = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
  private final Map<String, ObjectNode> initial = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
  private final Set<String> sensitive = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
  private final List<ObjectNode> logs = new ArrayList<>();
  private final AtomicBoolean cancelled = new AtomicBoolean();
  private PipelogiqClient client;

  public StageContext(JsonNode dispatch) {
    this.dispatch = normalizeDispatch(Objects.requireNonNull(dispatch));
    for (JsonNode item : this.dispatch.path("contextItems")) {
      String key = item.path("key").asText("");
      if (key.isBlank() || item.path("isDeleted").asBoolean()) continue;
      Object value;
      try {
        value = decode(item);
      } catch (RuntimeException ex) {
        value = item.path("value").asText();
      }
      values.put(key, value);
      ObjectNode baseline = encode(key, value, item.path("isSensitive").asBoolean());
      if (item.hasNonNull("valueType")) baseline.set("valueType", item.get("valueType"));
      initial.put(key, baseline);
      if (item.path("isSensitive").asBoolean()) sensitive.add(key);
    }
  }

  /** A supplied client is borrowed; this context never closes it. */
  public StageContext(JsonNode dispatch, PipelogiqClient client) {
    this(dispatch);
    this.client = Objects.requireNonNull(client, "client");
  }

  synchronized void bindClient(PipelogiqClient client) {
    if (this.client == null) this.client = client;
  }

  /** Shared application client available to worker handlers; no per-invocation connections. */
  public synchronized PipelogiqClient pipelogiq() {
    if (client == null)
      throw new IllegalStateException(
          "No Pipelogiq client is bound to this isolated context; supply one to HandlerRegistry or StageContext.");
    return client;
  }

  /** Accepts historical PascalCase .NET envelopes as well as current camelCase server messages. */
  static ObjectNode normalizeDispatch(JsonNode input) {
    ObjectNode node = Json.fields(input);
    normalizeKeys(
        node,
        List.of(
            "stageId",
            "pipelineId",
            "executionId",
            "attempt",
            "idempotencyKey",
            "timeoutSeconds",
            "stageHandlerName",
            "input",
            "contextItems",
            "traceparent",
            "tracestate",
            "traceId",
            "spanId"));
    for (JsonNode item : node.path("contextItems"))
      if (item instanceof ObjectNode object)
        normalizeKeys(object, List.of("key", "value", "valueType", "isSensitive", "isDeleted"));
    return node;
  }

  private static void normalizeKeys(ObjectNode object, List<String> names) {
    for (String name : names)
      if (!object.has(name)) {
        Iterator<String> keys = object.fieldNames();
        String match = null;
        while (keys.hasNext()) {
          String key = keys.next();
          if (key.equalsIgnoreCase(name)) {
            match = key;
            break;
          }
        }
        if (match != null) object.set(name, object.remove(match));
      }
  }

  public long pipelineId() {
    return dispatch.path("pipelineId").asLong();
  }

  public long stageId() {
    return dispatch.path("stageId").asLong();
  }

  public String executionId() {
    return text("executionId");
  }

  public int attempt() {
    return dispatch.path("attempt").asInt(1);
  }

  public String idempotencyKey() {
    return text("idempotencyKey");
  }

  public int timeoutSeconds() {
    return dispatch.path("timeoutSeconds").asInt();
  }

  public String traceparent() {
    return text("traceparent");
  }

  public String tracestate() {
    return text("tracestate");
  }

  public String traceId() {
    return text("traceId");
  }

  public String spanId() {
    return text("spanId");
  }

  private String text(String key) {
    return dispatch.path(key).isMissingNode() || dispatch.path(key).isNull()
        ? null
        : dispatch.path(key).asText();
  }

  public synchronized Object get(String key) {
    return values.get(key);
  }

  public synchronized <T> T get(String key, Class<T> type) {
    Objects.requireNonNull(type, "type");
    Object value = values.get(key);
    return type.isInstance(value) ? type.cast(value) : Json.MAPPER.convertValue(value, type);
  }

  /** Reads generic values such as a List of domain records without losing element types. */
  public synchronized <T> T get(String key, TypeReference<T> type) {
    return Json.MAPPER.convertValue(values.get(key), Objects.requireNonNull(type, "type"));
  }

  /** Missing/null data becomes MISSING_REQUIRED_DATA; incompatible present data is VALIDATION_ERROR. */
  public synchronized <T> T require(String key, Class<T> type) {
    Objects.requireNonNull(type, "type");
    requireValue(key);
    try {
      T result = get(key, type);
      if (result == null) throw new InvalidContextDataException(null);
      return result;
    } catch (IllegalArgumentException ex) {
      throw new InvalidContextDataException(ex);
    }
  }

  public synchronized <T> T require(String key, TypeReference<T> type) {
    Objects.requireNonNull(type, "type");
    requireValue(key);
    try {
      T result = get(key, type);
      if (result == null) throw new InvalidContextDataException(null);
      return result;
    } catch (IllegalArgumentException ex) {
      throw new InvalidContextDataException(ex);
    }
  }

  private void requireValue(String key) {
    validateKey(key);
    Object value = values.get(key);
    if (value == null || value instanceof JsonNode node && node.isNull())
      throw new MissingContextDataException();
  }

  public synchronized StageContext put(String key, Object value) {
    validateKey(key);
    values.put(key, value);
    return this;
  }

  public synchronized StageContext putSensitive(String key, Object value) {
    put(key, value);
    sensitive.add(key);
    return this;
  }

  public synchronized StageContext remove(String key) {
    validateKey(key);
    values.remove(key);
    return this;
  }

  public synchronized boolean isSensitive(String key) {
    return sensitive.contains(key);
  }

  public synchronized Map<String, Object> snapshot() {
    return Collections.unmodifiableMap(new LinkedHashMap<>(values));
  }

  public boolean isCancelled() {
    return cancelled.get() || Thread.currentThread().isInterrupted();
  }

  public void throwIfCancelled() {
    if (isCancelled()) throw new CancellationException("Stage execution cancelled.");
  }

  public void cancel() {
    cancelled.set(true);
  }

  public void logInfo(String message) {
    log("Information", message);
  }

  public void logWarning(String message) {
    log("Warning", message);
  }

  public void logError(String message) {
    log("Error", message);
  }

  public synchronized void log(String level, String message) {
    logs.add(
        Json.object()
            .put("stageId", stageId())
            .put("created", Instant.now().toString())
            .put("logLevel", level)
            .put("message", Objects.requireNonNull(message)));
  }

  public synchronized List<ObjectNode> logs() {
    return logs.stream().map(ObjectNode::deepCopy).toList();
  }

  public synchronized List<ObjectNode> delta() {
    List<ObjectNode> changes = new ArrayList<>();
    for (var entry : values.entrySet()) {
      ObjectNode before = initial.get(entry.getKey());
      String key = before == null ? entry.getKey() : before.path("key").asText();
      ObjectNode now = encode(key, entry.getValue(), sensitive.contains(key));
      if (before == null
          || !before.path("value").equals(now.path("value"))
          || !before.path("isSensitive").equals(now.path("isSensitive"))) changes.add(now);
    }
    for (var entry : initial.entrySet())
      if (!values.containsKey(entry.getKey())) {
        changes.add(entry.getValue().deepCopy().put("value", "null").put("isDeleted", true));
      }
    return changes;
  }

  /** Preserves .NET primitive type names; complex JSON is portable System.Object. */
  public static ObjectNode encode(String key, Object value, boolean sensitive) {
    validateKey(key);
    String type =
        value instanceof String || value instanceof Character
            ? "System.String"
            : value instanceof Boolean
                ? "System.Boolean"
                : value instanceof Byte || value instanceof Short || value instanceof Integer
                    ? "System.Int32"
                    : value instanceof Long
                        ? "System.Int64"
                        : value instanceof BigDecimal
                            ? "System.Decimal"
                            : value instanceof BigInteger
                                ? "System.Numerics.BigInteger"
                                : value instanceof Float
                                    ? "System.Single"
                                    : value instanceof Number
                                        ? "System.Double"
                                        : value instanceof Instant
                                                || value instanceof OffsetDateTime
                                                || value instanceof ZonedDateTime
                                            ? "System.DateTimeOffset"
                                            : value instanceof LocalDateTime
                                                ? "System.DateTime"
                                                : value instanceof UUID
                                                    ? "System.Guid"
                                                    : "System.Object";
    return Json.object()
        .put("key", key)
        .put("value", Json.write(value))
        .put("valueType", type)
        .put("isSensitive", sensitive)
        .put("isDeleted", false);
  }

  private static Object decode(JsonNode item) {
    String json = item.path("value").asText("null");
    String type = item.path("valueType").asText("").split(",", 2)[0].trim();
    Class<?> target =
        switch (type) {
          case "System.Decimal" -> BigDecimal.class;
          case "System.Numerics.BigInteger", "System.UInt64" -> BigInteger.class;
          case "System.Int64", "System.UInt32" -> Long.class;
          case "System.Single" -> Float.class;
          case "System.Double" -> Double.class;
          case "System.Guid" -> UUID.class;
          case "System.DateTimeOffset" -> OffsetDateTime.class;
          case "System.DateTime" ->
              json.matches(".*(?:Z|[+-][0-9]{2}:[0-9]{2})\\\"")
                  ? OffsetDateTime.class
                  : LocalDateTime.class;
          default -> Object.class;
        };
    try {
      if (target == OffsetDateTime.class)
        return OffsetDateTime.parse(Json.read(json, String.class));
      if (target == LocalDateTime.class) return LocalDateTime.parse(Json.read(json, String.class));
      return Json.read(json, target);
    } catch (RuntimeException ex) {
      return Json.read(json, Object.class);
    }
  }

  private static void validateKey(String key) {
    if (key == null || key.isBlank())
      throw new IllegalArgumentException("Context key is required.");
  }

  ObjectNode metadata() {
    return dispatch.deepCopy();
  }

  TraceContext.Scope startTrace() {
    String parent = traceparent();
    if (parent == null) {
      Object contextParent = get("traceparent");
      if (contextParent instanceof String p) parent = p;
    }
    String state = tracestate();
    if (state == null && get("tracestate") instanceof String s) state = s;
    TraceContext incoming = null;
    if (parent != null
        && parent.matches("[0-9a-f]{2}-[0-9a-f]{32}-[0-9a-f]{16}-[0-9a-f]{2}")
        && !parent.substring(3, 35).equals("0".repeat(32))
        && !parent.substring(36, 52).equals("0".repeat(16))
        && !parent.startsWith("ff")) {
      incoming = new TraceContext("00" + parent.substring(2), state);
    }
    TraceContext.Scope scope = TraceContext.startSpan("pipelogiq.stage", incoming);
    String current = scope.context().traceparent();
    String trace = current.substring(3, 35);
    String span = current.substring(36, 52);
    dispatch.put("traceparent", current).put("traceId", trace).put("spanId", span);
    put("traceparent", current);
    state = scope.context().tracestate();
    if (state != null && !state.isBlank()) {
      dispatch.put("tracestate", state);
      put("tracestate", state);
    }
    return scope;
  }
}
