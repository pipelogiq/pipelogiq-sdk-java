package io.pipelogiq.sdk.core;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import io.pipelogiq.sdk.core.api.*;
import io.pipelogiq.sdk.core.builders.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;

class CoreContractsTest {
  private HttpServer server;
  private PipelogiqApiClient api;
  private final AtomicReference<String> path = new AtomicReference<>(),
      method = new AtomicReference<>(),
      key = new AtomicReference<>(),
      session = new AtomicReference<>();
  private final AtomicReference<JsonNode> body = new AtomicReference<>();
  private final AtomicInteger code = new AtomicInteger(200);
  private String response = "{}";

  @BeforeEach
  void setup() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          path.set(exchange.getRequestURI().toASCIIString());
          method.set(exchange.getRequestMethod());
          key.set(exchange.getRequestHeaders().getFirst("X-API-Key"));
          session.set(exchange.getRequestHeaders().getFirst("X-Worker-Session"));
          String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          body.set(raw.isBlank() ? null : Json.parse(raw));
          exchange.getResponseHeaders().set("Retry-After", "3");
          byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(code.get(), code.get() == 204 ? -1 : bytes.length);
          if (code.get() != 204) exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    api =
        new PipelogiqApiClient(
            PipelogiqOptions.builder()
                .apiUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/base/")
                .apiKey("key-A")
                .build());
  }

  @AfterEach
  void cleanup() {
    api.close();
    server.stop(0);
  }

  @Test
  void pathAuthenticationAndEncodedNames() {
    api.getSchedule("daily / ☕");
    assertEquals("/v1/base/schedules/daily%20%2F%20%E2%98%95", path.get());
    assertEquals("key-A", key.get());
    api.request(
        "POST",
        "jobs/pull",
        Json.object(),
        Duration.ofSeconds(2),
        Map.of("X-Worker-Session", "session-token", "Authorization", "Bearer session-token"));
    assertEquals("session-token", session.get());
  }

  @Test
  void nullableResponsesAndStructuredFailure() {
    code.set(204);
    assertTrue(api.request("POST", "empty", null).isNull());
    code.set(429);
    response = "{\"error\":\"private\"}";
    ApiException e = assertThrows(ApiException.class, () -> api.getPipeline(1));
    assertEquals(429, e.statusCode());
    assertEquals(Duration.ofSeconds(3), e.retryAfter());
    assertEquals(response, e.body());
    assertFalse(e.getMessage().contains("private"));
  }

  @Test
  void normalAndIdempotentCreateShape() {
    try (var builder =
        PipelineBuilder.create("wire-test", api)
            .withAction(
                "work",
                "Handler",
                Map.of("amount", 42),
                new StageOptions()
                    .maxRetries(2)
                    .runNextIfFailed(false)
                    .retryOnErrorCodes("TIMEOUT")
                    .jitter(false))
            .addSensitiveContextItem("private", "secret")) {
      builder.send();
      assertEquals("/v1/base/pipelines", path.get());
      assertEquals("{\"amount\":42}", body.get().path("stages").get(0).path("input").asText());
      assertEquals("key-A", body.get().path("apiKey").asText());
      builder.withIdempotencyKey("once");
      response = "{\"created\":false,\"pipeline\":{\"id\":42}}";
      JsonNode created = builder.send();
      assertEquals(42, created.path("id").asInt());
      assertTrue(created.path("wasExisting").asBoolean());
      assertEquals("once", created.path("idempotencyKey").asText());
      assertEquals("/v1/base/pipelines/idempotent", path.get());
      assertFalse(body.get().has("apiKey"));
    }
  }

  @Test
  void contextLabelsSnapshotsAndStrings() {
    var mutable = new ArrayList<>(List.of("a"));
    try (var builder =
        PipelineBuilder.create("p", api)
            .withAction("s", "Handler", "plain text")
            .addLabel("tenant", "one")
            .addContextItem("items", mutable)
            .addSensitiveContextItem("secret", "shh")) {
      mutable.add("b");
      ObjectNode first = builder.build();
      first.withArray("stages").removeAll();
      JsonNode second = builder.build();
      assertEquals(1, second.path("stages").size());
      assertEquals("\"plain text\"", second.path("stages").get(0).path("input").asText());
      assertEquals("tenant", second.path("pipelineKeywords").get(0).path("key").asText());
      assertFalse(second.has("labels"));
      assertEquals("[\"a\"]", second.path("pipelineContextItems").get(0).path("value").asText());
      assertTrue(second.path("pipelineContextItems").get(1).path("isSensitive").asBoolean());
    }
  }

  @Test
  void optionsOnlyOverloadDoesNotBecomeInput() {
    try (var pipeline =
            PipelineBuilder.create("p", api)
                .withAction("s", "Handler", new StageOptions().maxRetries(3));
        var schedule =
            ScheduleBuilder.create("s", api)
                .every(Duration.ofSeconds(10))
                .withAction("s", "Handler", new StageOptions().timeOut(5))) {
      var stage = pipeline.build().path("stages").get(0);
      assertFalse(stage.has("input"));
      assertEquals(3, stage.path("options").path("maxRetries").asInt());
      var scheduled = schedule.build().path("definition").path("stages").get(0);
      assertFalse(scheduled.has("input"));
      assertEquals(5, scheduled.path("options").path("timeOut").asInt());
    }
  }

  @Test
  void explicitTraceScopeAndScheduleExclusion() {
    var trace =
        new TraceContext("00-12345678901234567890123456789012-1234567890123456-01", "vendor=value");
    try (var scope = trace.makeCurrent();
        var builder = PipelineBuilder.create("p", api)) {
      var values = builder.build().path("pipelineContextItems");
      assertEquals(Json.write(trace.traceparent()), values.get(0).path("value").asText());
      assertEquals(Json.write("vendor=value"), values.get(1).path("value").asText());
    }
    assertNull(TraceContext.current());
    try (var schedule =
        ScheduleBuilder.create("s", api)
            .cron("0 9 * * 1-5", "Europe/Tallinn")
            .addContextItem("traceparent", "private-trace")
            .addContextItem("business", 1)
            .withAction("job", "Handler")) {
      schedule.apply();
      var d = body.get().path("definition");
      assertFalse(d.has("apiKey"));
      assertFalse(d.has("idempotencyKey"));
      assertEquals(1, d.path("pipelineContextItems").size());
      assertEquals("Cron", body.get().path("kind").asText());
      assertEquals("Europe/Tallinn", body.get().path("timeZone").asText());
      schedule.every(Duration.ofSeconds(10));
      assertFalse(schedule.build().has("cronExpression"));
      schedule.runOnceAt(Instant.now().plusSeconds(600));
      assertFalse(schedule.build().has("intervalSeconds"));
    }
  }

  @Test
  void scheduleValidation() {
    try (var s = ScheduleBuilder.create("s", api)) {
      assertThrows(IllegalStateException.class, s::build);
      assertThrows(IllegalArgumentException.class, () -> s.every(Duration.ofMillis(10001)));
      assertThrows(IllegalArgumentException.class, () -> s.every(Duration.ofSeconds(9)));
      assertThrows(IllegalArgumentException.class, () -> s.cron("* * * * * *"));
      assertThrows(DateTimeException.class, () -> s.cron("* * * * *", "invalid/zone"));
      assertThrows(IllegalArgumentException.class, () -> s.jitter(Duration.ofSeconds(3601)));
      assertThrows(IllegalArgumentException.class, () -> s.catchup("All", 1001));
      assertThrows(IllegalArgumentException.class, () -> s.overlapPolicy("invalid"));
    }
  }

  @Test
  void scheduleActionsAndPagination() {
    api.pauseSchedule("a b");
    assertEquals("/v1/base/schedules/a%20b/pause", path.get());
    api.resumeSchedule("a");
    api.archiveSchedule("a");
    api.triggerSchedule("a", Map.of("override", true));
    assertTrue(body.get().path("input").path("override").asBoolean());
    api.listSchedules("Active", "a+b", 20);
    assertEquals("/v1/base/schedules?status=Active&cursor=a%2Bb&limit=20", path.get());
    api.scheduleRuns("a", null, 1);
    assertEquals("/v1/base/schedules/a/runs?limit=1", path.get());
    assertThrows(IllegalArgumentException.class, () -> api.listSchedules(null, null, 201));
  }

  @Test
  void approvalsAppendLogsAndEvents() {
    assertThrows(IllegalArgumentException.class, () -> api.resumeStage(1, false, ""));
    api.resumeStage(1, false, "No");
    assertFalse(body.get().path("approved").asBoolean());
    ObjectNode stage = Json.object().put("stageName", "dynamic").put("stageHandlerName", "Handler");
    stage.set("input", Json.value(Map.of("value", 3)));
    api.appendStages(1, List.of(stage));
    assertEquals("{\"value\":3}", body.get().path("stages").get(0).path("input").asText());
    assertTrue(stage.path("input").isObject());
    try (var log = LogBuilder.create("Information", "hello", api).addLabel("suite", "test")) {
      log.send();
      assertEquals("test", body.get().path("keywords").get(0).path("value").asText());
    }
    try (var event = EventBuilder.create("event", "Handler", api)) {
      event.send();
      assertTrue(body.get().path("stages").get(0).path("isEvent").asBoolean());
    }
  }

  @Test
  void failBeforeSendingInvalidPathsAndIds() {
    assertThrows(
        IllegalArgumentException.class, () -> api.request("GET", "https://elsewhere.test", null));
    assertThrows(IllegalArgumentException.class, () -> api.getPipeline(0));
    assertThrows(IllegalArgumentException.class, () -> api.pullJob("q", 21, "session"));
    api.close();
    assertThrows(IllegalStateException.class, () -> api.getPipeline(1));
  }

  @Test
  void optionsNeverPrintCredentialsAndAreImmutable() {
    var b = PipelogiqOptions.builder().apiKey("super-secret");
    var a = b.build();
    b.apiKey("other");
    assertEquals("super-secret", a.apiKey());
    assertFalse(a.toString().contains("super-secret"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PipelogiqOptions.builder().apiKey("x").apiUrl("https://user:pass@host").build());
  }
}
