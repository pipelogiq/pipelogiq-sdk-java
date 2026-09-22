package io.pipelogiq.sdk.core.api;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.pipelogiq.sdk.core.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/**
 * Application-scoped client. Caller-owned HttpClient settings are preserved. No implicit retries of
 * writes.
 */
public class PipelogiqApiClient implements AutoCloseable {
  private final PipelogiqOptions options;
  private final HttpClient http;
  private final Set<CompletableFuture<?>> pending = ConcurrentHashMap.newKeySet();
  private volatile boolean closed;

  public PipelogiqApiClient(PipelogiqOptions options) {
    this(
        options,
        HttpClient.newBuilder()
            .connectTimeout(options.apiTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .build());
  }

  public PipelogiqApiClient(PipelogiqOptions options, HttpClient http) {
    this.options = Objects.requireNonNull(options);
    this.http = Objects.requireNonNull(http);
  }

  public PipelogiqOptions options() {
    return options;
  }

  public JsonNode request(String method, String path, Object body) {
    return request(method, path, body, options.apiTimeout(), Map.of());
  }

  public JsonNode request(String method, String path, Object body, Duration timeout) {
    return request(method, path, body, timeout, Map.of());
  }

  public JsonNode request(
      String method, String path, Object body, Duration timeout, Map<String, String> headers) {
    CompletableFuture<JsonNode> future = requestAsync(method, path, body, timeout, headers);
    try {
      return future.get();
    } catch (InterruptedException e) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw new CancellationException("API request interrupted");
    } catch (ExecutionException e) {
      if (e.getCause() instanceof RuntimeException r) throw r;
      throw new CompletionException(e.getCause());
    }
  }

  public CompletableFuture<JsonNode> requestAsync(String method, String path, Object body) {
    return requestAsync(method, path, body, options.apiTimeout(), Map.of());
  }

  public CompletableFuture<JsonNode> requestAsync(
      String method, String path, Object body, Duration timeout, Map<String, String> headers) {
    if (closed) throw new IllegalStateException("API client is closed");
    if (path.contains("://") || path.startsWith("//") || path.contains("#"))
      throw new IllegalArgumentException("Expected a relative API path");
    String base = options.apiUrl().toString().replaceAll("/+$", "");
    URI uri = URI.create(base + "/" + path.replaceAll("^/+", ""));
    HttpRequest.Builder builder =
        HttpRequest.newBuilder(uri)
            .timeout(timeout)
            .header("Accept", "application/json")
            .header("X-API-Key", options.apiKey());
    headers.forEach(builder::setHeader);
    if (body != null) builder.header("Content-Type", "application/json; charset=utf-8");
    builder.method(
        method,
        body == null
            ? HttpRequest.BodyPublishers.noBody()
            : HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8));
    CompletableFuture<HttpResponse<String>> transport =
        http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    CompletableFuture<JsonNode> result = new CompletableFuture<>();
    pending.add(result);
    transport.whenComplete(
        (response, error) -> {
          if (error != null) result.completeExceptionally(error);
          else {
            try {
              if (response.statusCode() < 200 || response.statusCode() >= 300)
                throw new ApiException(
                    response.statusCode(),
                    response.body(),
                    retryAfter(response.headers().firstValue("Retry-After").orElse(null)));
              result.complete(
                  response.statusCode() == 204 || response.body().isBlank()
                      ? NullNode.instance
                      : Json.parse(response.body()));
            } catch (RuntimeException e) {
              result.completeExceptionally(e);
            }
          }
        });
    result.whenComplete(
        (r, e) -> {
          pending.remove(result);
          if (result.isCancelled()) transport.cancel(true);
        });
    if (closed) result.cancel(true);
    return result;
  }

  private static Duration retryAfter(String value) {
    if (value == null) return null;
    try {
      return Duration.ofSeconds(Math.max(0, Long.parseLong(value.trim())));
    } catch (RuntimeException ignored) {
      try {
        Duration d =
            Duration.between(
                Instant.now(),
                ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant());
        return d.isNegative() ? Duration.ZERO : d;
      } catch (RuntimeException invalid) {
        return null;
      }
    }
  }

  public JsonNode createPipeline(ObjectNode pipeline) {
    return await(createPipelineAsync(pipeline));
  }

  public CompletableFuture<JsonNode> createPipelineAsync(ObjectNode pipeline) {
    ObjectNode payload = normalizePipeline(pipeline);
    String key = payload.path("idempotencyKey").asText("");
    if (key.isBlank()) {
      payload.put("apiKey", options.apiKey());
      return requestAsync("POST", "pipelines", payload);
    }
    payload.remove("apiKey");
    return mapCancellable(
        requestAsync("POST", "pipelines/idempotent", payload),
        r -> {
          if (!r.path("pipeline").isObject())
            throw new IllegalStateException("Idempotent response is missing pipeline");
          ObjectNode p = (ObjectNode) r.get("pipeline").deepCopy();
          p.put(
              "wasExisting",
              r.path("wasExisting").asBoolean()
                  || (r.has("created") && !r.path("created").asBoolean()));
          if (!p.hasNonNull("idempotencyKey")) p.put("idempotencyKey", key);
          return p;
        });
  }

  public JsonNode getPipeline(long id) {
    return await(getPipelineAsync(id));
  }

  public CompletableFuture<JsonNode> getPipelineAsync(long id) {
    return requestAsync("GET", "pipelines/" + id(id), null);
  }

  /** Gets a pipeline with a caller-specified request deadline, useful for bounded polling. */
  public CompletableFuture<JsonNode> getPipelineAsync(long id, Duration timeout) {
    return requestAsync("GET", "pipelines/" + id(id), null, timeout, Map.of());
  }

  public JsonNode getPipelineByIdempotencyKey(String key) {
    return await(getPipelineByIdempotencyKeyAsync(key));
  }

  public CompletableFuture<JsonNode> getPipelineByIdempotencyKeyAsync(String key) {
    return requestAsync(
        "POST",
        "pipelines/by-idempotency-key",
        Json.object().put("idempotencyKey", required(key, "idempotencyKey").trim()));
  }

  public JsonNode cancelPipeline(long id) {
    return await(cancelPipelineAsync(id));
  }

  public CompletableFuture<JsonNode> cancelPipelineAsync(long id) {
    return requestAsync("POST", "pipelines/" + id(id) + "/cancel", Json.object());
  }

  public JsonNode appendStages(long id, List<ObjectNode> stages) {
    return await(appendStagesAsync(id, stages));
  }

  public CompletableFuture<JsonNode> appendStagesAsync(long id, List<ObjectNode> stages) {
    ArrayNode array = Json.MAPPER.createArrayNode();
    stages.forEach(s -> array.add(normalizeStage(s)));
    return requestAsync(
        "POST", "pipelines/" + id(id) + "/stages", Json.object().set("stages", array));
  }

  public JsonNode resumeStage(long id, boolean approved, String reason) {
    return await(resumeStageAsync(id, approved, reason));
  }

  public CompletableFuture<JsonNode> resumeStageAsync(long id, boolean approved, String reason) {
    if (!approved) required(reason, "rejectionReason");
    ObjectNode body = Json.object().put("approved", approved);
    if (reason != null) body.put("rejectionReason", reason);
    return requestAsync("POST", "stages/" + id(id) + "/resume", body);
  }

  public JsonNode bootstrap(ObjectNode body) {
    return request(
        "POST",
        "workers/bootstrap",
        body,
        options.apiTimeout(),
        Map.of("Authorization", "Bearer " + options.apiKey()));
  }

  public CompletableFuture<JsonNode> bootstrapAsync(ObjectNode body) {
    return requestAsync(
        "POST",
        "workers/bootstrap",
        body,
        options.apiTimeout(),
        Map.of("Authorization", "Bearer " + options.apiKey()));
  }

  public JsonNode heartbeat(String session, ObjectNode body) {
    return sessionRequest("workers/heartbeat", body, session);
  }

  public CompletableFuture<JsonNode> heartbeatAsync(String session, ObjectNode body) {
    return sessionRequestAsync("workers/heartbeat", body, session);
  }

  public JsonNode workerEvents(String session, ObjectNode body) {
    return sessionRequest("workers/events", body, session);
  }

  public CompletableFuture<JsonNode> workerEventsAsync(String session, ObjectNode body) {
    return sessionRequestAsync("workers/events", body, session);
  }

  public JsonNode shutdown(String session, ObjectNode body) {
    return sessionRequest("workers/shutdown", body, session);
  }

  public CompletableFuture<JsonNode> shutdownAsync(String session, ObjectNode body) {
    return sessionRequestAsync("workers/shutdown", body, session);
  }

  public JsonNode acquireLease(long id, String session, ObjectNode body) {
    return sessionRequest("stages/" + id(id) + "/lease/acquire", body, session);
  }

  public CompletableFuture<JsonNode> acquireLeaseAsync(long id, String session, ObjectNode body) {
    return sessionRequestAsync("stages/" + id(id) + "/lease/acquire", body, session);
  }

  public JsonNode renewLease(long id, String session, ObjectNode body) {
    return sessionRequest("stages/" + id(id) + "/lease/renew", body, session);
  }

  public CompletableFuture<JsonNode> renewLeaseAsync(long id, String session, ObjectNode body) {
    return sessionRequestAsync("stages/" + id(id) + "/lease/renew", body, session);
  }

  public JsonNode pullJob(String queue, int waitSeconds, String session) {
    if (waitSeconds < 0 || waitSeconds > 20)
      throw new IllegalArgumentException("waitSeconds must be 0..20");
    return request(
        "POST",
        "jobs/pull",
        Json.object().put("queue", required(queue, "queue")).put("waitSeconds", waitSeconds),
        options.apiTimeout().plusSeconds(waitSeconds),
        sessionHeaders(session));
  }

  public CompletableFuture<JsonNode> pullJobAsync(String queue, int waitSeconds, String session) {
    if (waitSeconds < 0 || waitSeconds > 20)
      throw new IllegalArgumentException("waitSeconds must be 0..20");
    return requestAsync(
        "POST",
        "jobs/pull",
        Json.object().put("queue", required(queue, "queue")).put("waitSeconds", waitSeconds),
        options.apiTimeout().plusSeconds(waitSeconds),
        sessionHeaders(session));
  }

  public JsonNode ackJob(String token, boolean requeue) {
    return request(
        "POST",
        "jobs/ack",
        Json.object().put("token", required(token, "token")).put("requeue", requeue));
  }

  public CompletableFuture<JsonNode> ackJobAsync(String token, boolean requeue) {
    return requestAsync(
        "POST",
        "jobs/ack",
        Json.object().put("token", required(token, "token")).put("requeue", requeue));
  }

  public JsonNode postStageResult(long id, String session, ObjectNode body) {
    ObjectNode copy = body.deepCopy();
    if (copy.path("appendedStages").isArray()) {
      ArrayNode stages = Json.MAPPER.createArrayNode();
      copy.get("appendedStages").forEach(s -> stages.add(normalizeStage((ObjectNode) s)));
      copy.set("appendedStages", stages);
    }
    return sessionRequest("stages/" + id(id) + "/result", copy, session);
  }

  public CompletableFuture<JsonNode> postStageResultAsync(
      long id, String session, ObjectNode body) {
    ObjectNode copy = body.deepCopy();
    if (copy.path("appendedStages").isArray()) {
      ArrayNode stages = Json.MAPPER.createArrayNode();
      copy.get("appendedStages").forEach(s -> stages.add(normalizeStage((ObjectNode) s)));
      copy.set("appendedStages", stages);
    }
    return sessionRequestAsync("stages/" + id(id) + "/result", copy, session);
  }

  private JsonNode sessionRequest(String path, Object body, String session) {
    return request("POST", path, body, options.apiTimeout(), sessionHeaders(session));
  }

  private CompletableFuture<JsonNode> sessionRequestAsync(
      String path, Object body, String session) {
    return requestAsync("POST", path, body, options.apiTimeout(), sessionHeaders(session));
  }

  private static Map<String, String> sessionHeaders(String session) {
    required(session, "workerSessionToken");
    return Map.of("X-Worker-Session", session);
  }

  public JsonNode postLog(ObjectNode body) {
    ObjectNode copy = body.deepCopy();
    copy.put("apiKey", options.apiKey());
    return request("POST", "logs", copy);
  }

  public CompletableFuture<JsonNode> postLogAsync(ObjectNode body) {
    ObjectNode copy = body.deepCopy();
    copy.put("apiKey", options.apiKey());
    return requestAsync("POST", "logs", copy);
  }

  public JsonNode putSchedule(String name, ObjectNode body) {
    return await(putScheduleAsync(name, body));
  }

  public CompletableFuture<JsonNode> putScheduleAsync(String name, ObjectNode body) {
    ObjectNode copy = body.deepCopy();
    if (!copy.path("definition").isObject())
      throw new IllegalArgumentException("Schedule definition is required");
    ObjectNode definition = normalizePipeline((ObjectNode) copy.get("definition"));
    definition.remove(List.of("apiKey", "idempotencyKey"));
    ArrayNode context = Json.MAPPER.createArrayNode();
    definition
        .path("pipelineContextItems")
        .forEach(
            item -> {
              String key = item.path("key").asText();
              if (!key.equalsIgnoreCase("traceparent") && !key.equalsIgnoreCase("tracestate"))
                context.add(item);
            });
    definition.set("pipelineContextItems", context);
    copy.set("definition", definition);
    return requestAsync("PUT", "schedules/" + segment(name), copy);
  }

  public JsonNode getSchedule(String name) {
    return await(getScheduleAsync(name));
  }

  public CompletableFuture<JsonNode> getScheduleAsync(String name) {
    return requestAsync("GET", "schedules/" + segment(name), null);
  }

  public JsonNode listSchedules(String status, String cursor, Integer limit) {
    return await(listSchedulesAsync(status, cursor, limit));
  }

  public CompletableFuture<JsonNode> listSchedulesAsync(
      String status, String cursor, Integer limit) {
    return requestAsync("GET", "schedules" + query(status, cursor, limit), null);
  }

  public JsonNode scheduleRuns(String name, String cursor, Integer limit) {
    return await(scheduleRunsAsync(name, cursor, limit));
  }

  public CompletableFuture<JsonNode> scheduleRunsAsync(String name, String cursor, Integer limit) {
    return requestAsync(
        "GET", "schedules/" + segment(name) + "/runs" + query(null, cursor, limit), null);
  }

  public JsonNode pauseSchedule(String name) {
    return await(pauseScheduleAsync(name));
  }

  public CompletableFuture<JsonNode> pauseScheduleAsync(String name) {
    return scheduleActionAsync(name, "pause", Json.object());
  }

  public JsonNode resumeSchedule(String name) {
    return await(resumeScheduleAsync(name));
  }

  public CompletableFuture<JsonNode> resumeScheduleAsync(String name) {
    return scheduleActionAsync(name, "resume", Json.object());
  }

  public JsonNode archiveSchedule(String name) {
    return await(archiveScheduleAsync(name));
  }

  public CompletableFuture<JsonNode> archiveScheduleAsync(String name) {
    return scheduleActionAsync(name, "archive", Json.object());
  }

  public JsonNode triggerSchedule(String name, Object input) {
    return await(triggerScheduleAsync(name, input));
  }

  public CompletableFuture<JsonNode> triggerScheduleAsync(String name, Object input) {
    return scheduleActionAsync(name, "trigger", Json.object().set("input", Json.value(input)));
  }

  private CompletableFuture<JsonNode> scheduleActionAsync(String name, String action, Object body) {
    return requestAsync("POST", "schedules/" + segment(name) + "/" + action, body);
  }

  public static ObjectNode normalizePipeline(ObjectNode input) {
    ObjectNode result = Json.object();
    for (String field :
        List.of("name", "apiKey", "idempotencyKey", "pipelineKeywords", "pipelineContextItems"))
      if (input.has(field)) result.set(field, input.get(field).deepCopy());
    ArrayNode stages = Json.MAPPER.createArrayNode();
    input.path("stages").forEach(stage -> stages.add(normalizeStage((ObjectNode) stage)));
    result.set("stages", stages);
    return result;
  }

  public static ObjectNode normalizeStage(ObjectNode input) {
    ObjectNode result = Json.object();
    for (String field : List.of("stageName", "stageHandlerName", "options", "isEvent"))
      if (input.has(field)) result.set(field, input.get(field).deepCopy());
    JsonNode value = input.get("input");
    if (value != null && !value.isNull())
      result.put("input", value.isTextual() ? value.asText() : Json.write(value));
    return result;
  }

  private static String query(String status, String cursor, Integer limit) {
    if (limit != null && (limit < 1 || limit > 200))
      throw new IllegalArgumentException("limit must be 1..200");
    List<String> parts = new ArrayList<>();
    if (status != null && !status.isBlank()) {
      if (!List.of("Active", "Paused", "Archived").contains(status))
        throw new IllegalArgumentException("Invalid schedule status");
      parts.add("status=" + segment(status));
    }
    if (cursor != null && !cursor.isBlank()) parts.add("cursor=" + segment(cursor));
    if (limit != null) parts.add("limit=" + limit);
    return parts.isEmpty() ? "" : "?" + String.join("&", parts);
  }

  private static String required(String v, String n) {
    return PipelogiqOptions.required(v, n);
  }

  private static long id(long id) {
    if (id <= 0) throw new IllegalArgumentException("ID must be positive");
    return id;
  }

  public static String segment(String value) {
    return URLEncoder.encode(required(value, "name").trim(), StandardCharsets.UTF_8)
        .replace("+", "%20");
  }

  public static <T> T await(CompletableFuture<T> future) {
    try {
      return future.get();
    } catch (InterruptedException e) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw new CancellationException("Interrupted");
    } catch (ExecutionException e) {
      if (e.getCause() instanceof RuntimeException r) throw r;
      throw new CompletionException(e.getCause());
    }
  }

  /** Maps a result without losing cancellation of the underlying HTTP request. */
  public static <T, R> CompletableFuture<R> mapCancellable(
      CompletableFuture<T> source, Function<T, R> mapper) {
    CompletableFuture<R> mapped = new CompletableFuture<>();
    source.whenComplete(
        (value, error) -> {
          if (error != null) mapped.completeExceptionally(error);
          else
            try {
              mapped.complete(mapper.apply(value));
            } catch (RuntimeException e) {
              mapped.completeExceptionally(e);
            }
        });
    mapped.whenComplete(
        (value, error) -> {
          if (mapped.isCancelled()) source.cancel(true);
        });
    return mapped;
  }

  @Override
  public void close() {
    closed = true;
    pending.forEach(f -> f.cancel(true));
  }
}
