package io.pipelogiq.sdk.core;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.builders.*;
import io.pipelogiq.sdk.core.client.*;
import io.pipelogiq.sdk.core.execution.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;

class TypedClientTest {
  record Order(String id) {}

  @Stage("orders.validate.v1")
  static final class RenamedHandler implements StageHandler<Order> {
    public StageResult execute(Order input, StageContext context) {
      return StageResult.success(input.id());
    }
  }

  @Stage("orders.record")
  static final class RecordOrder implements NoInputStageHandler {
    public StageResult execute(StageContext context) {
      return StageResult.success("Recorded");
    }
  }

  private HttpServer server;
  private PipelogiqApiClient api;
  private PipelogiqClient client;
  private final AtomicReference<JsonNode> body = new AtomicReference<>();
  private final AtomicReference<String> path = new AtomicReference<>(),
      method = new AtomicReference<>();
  private volatile String response = "{\"id\":12,\"status\":\"Running\"}";

  @BeforeEach
  void setup() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          path.set(exchange.getRequestURI().toASCIIString());
          method.set(exchange.getRequestMethod());
          String content =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          body.set(content.isEmpty() ? null : Json.parse(content));
          byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();
    api =
        new PipelogiqApiClient(
            PipelogiqOptions.builder()
                .apiUrl("http://127.0.0.1:" + server.getAddress().getPort())
                .apiKey("fixture-key")
                .build());
    client = new PipelogiqClient(api);
  }

  @AfterEach
  void cleanup() {
    client.close();
    api.close();
    server.stop(0);
  }

  @Test
  void typedPipelineUsesStableNamesAndHidesWireRepresentation() {
    response = "{\"id\":42,\"status\":\"Running\",\"futureServerField\":{\"value\":8}}";
    var pipeline =
        client
            .pipeline("Orders")
            .label("service", "orders")
            .context("source", "test")
            .stage(
                RenamedHandler.class,
                new Order("A"),
                new StageOptions().maxRetries(2).backoff(Backoff.EXPONENTIAL))
            .stage(RecordOrder.class)
            .send();
    assertEquals(42, pipeline.id());
    assertEquals(PipelineStatus.RUNNING, pipeline.status());
    assertEquals(
        "orders.validate.v1", body.get().path("stages").get(0).path("stageHandlerName").asText());
    assertEquals("{\"id\":\"A\"}", body.get().path("stages").get(0).path("input").asText());
    assertEquals(
        "exponential", body.get().path("stages").get(0).path("options").path("backoff").asText());
    assertFalse(body.get().path("stages").get(1).has("input"));
    pipeline.raw().withObject("/futureServerField").put("value", 9);
    assertEquals(8, pipeline.raw().path("futureServerField").path("value").asInt());
  }

  @Test
  void referencesSupportStandaloneProducersAndGenericPayloads() {
    StageRef<List<Order>> batch = StageRef.of("orders.batch", new TypeReference<List<Order>>() {});
    client
        .pipeline("Batch")
        .stage(batch, List.of(new Order("A")))
        .stage(StageRef.noInput("orders.done"))
        .send();
    assertEquals(
        "orders.batch", body.get().path("stages").get(0).path("stageHandlerName").asText());
    assertEquals("[{\"id\":\"A\"}]", body.get().path("stages").get(0).path("input").asText());
    assertEquals(Order.class, batch.inputType().getContentType().getRawClass());
    assertThrows(
        IllegalArgumentException.class, () -> client.pipeline("Bad").stage(RenamedHandler.class));
    assertThrows(
        IllegalArgumentException.class,
        () -> client.pipeline("Bad").stage(RenamedHandler.class, "wrong type"));
  }

  @Test
  void primitiveReferencesAcceptBoxedValuesAndPreserveArraysAndNoInput() {
    assertPrimitiveReference(boolean.class, true);
    assertPrimitiveReference(byte.class, (byte) 1);
    assertPrimitiveReference(short.class, (short) 2);
    assertPrimitiveReference(char.class, 'a');
    assertPrimitiveReference(int.class, 3);
    assertPrimitiveReference(long.class, 4L);
    assertPrimitiveReference(float.class, 5.5f);
    assertPrimitiveReference(double.class, 6.5d);
    assertPrimitiveReference(Integer.class, 7);
    assertPrimitiveReference(int[].class, new int[] {1, 2});
    StageRef<Void> nothing = StageRef.of("no-input", void.class);
    assertEquals(Void.class, nothing.inputType().getRawClass());
    client.pipeline("No input").stage(nothing).send();
    assertFalse(body.get().path("stages").get(0).has("input"));
  }

  private <T> void assertPrimitiveReference(Class<T> token, T input) {
    StageRef<T> reference = StageRef.of("primitive-input", token);
    assertEquals(input.getClass(), reference.inputType().getRawClass());
    client.pipeline("Primitive payload").stage(reference, input).send();
    assertEquals(Json.write(input), body.get().path("stages").get(0).path("input").asText());
  }

  @Test
  void eventLogAndStoredDefinitionUseSharedClientWithoutManualResources() {
    client.event("Order recorded", RecordOrder.class).send();
    assertTrue(body.get().path("stages").get(0).path("isEvent").asBoolean());
    assertEquals(
        "orders.record", body.get().path("stages").get(0).path("stageHandlerName").asText());
    response =
        "{\"message\":\"Ready\",\"logLevel\":\"Information\",\"keywords\":[{\"key\":\"service\",\"value\":\"orders\"}]}";
    var log = client.log(LogLevel.INFORMATION, "Ready").label("service", "orders").send();
    assertEquals(LogLevel.INFORMATION, log.level());
    assertEquals("orders", log.labels().get(0).value());
    assertEquals("/logs", path.get());
    var draft =
        client.pipeline("Snapshot").idempotencyKey("A").stage(RenamedHandler.class, new Order("A"));
    var definition = draft.definition();
    draft.stage(RecordOrder.class);
    assertEquals(1, definition.stages().size());
    assertEquals(new Order("A"), definition.stages().get(0).input(Order.class));
    assertFalse(definition.raw().has("apiKey"));
    assertFalse(definition.raw().has("idempotencyKey"));
  }

  @Test
  void idempotencyAndExistingLowLevelClassOverloadsUseStableNames() {
    response = "{\"created\":false,\"pipeline\":{\"id\":42}}";
    var result =
        client
            .pipeline("Orders")
            .idempotencyKey("order-A")
            .stage(RenamedHandler.class, new Order("A"))
            .send();
    assertTrue(result.wasExisting());
    assertEquals("order-A", result.idempotencyKey());
    assertEquals("/pipelines/idempotent", path.get());
    assertFalse(body.get().has("apiKey"));
    try (var builder =
        PipelineBuilder.create("Legacy", api)
            .withAction("Validate", RenamedHandler.class, new Order("A"))) {
      assertEquals(
          "orders.validate.v1",
          builder.build().path("stages").get(0).path("stageHandlerName").asText());
    }
    try (var builder =
        PipelineBuilder.create("Legacy", api)
            .withAction(RecordOrder.class, new StageOptions().maxRetries(3))) {
      assertFalse(builder.build().path("stages").get(0).has("input"));
      assertEquals(
          3, builder.build().path("stages").get(0).path("options").path("maxRetries").asInt());
    }
  }

  @Test
  void typedSchedulePoliciesAndManagementCoverExistingRoutes() {
    response = "{\"id\":3,\"name\":\"orders / daily\",\"status\":\"Active\",\"kind\":\"Cron\"}";
    var schedule =
        client
            .schedule("orders / daily")
            .cron("0 9 * * 1-5", "Europe/Tallinn")
            .overlapPolicy(OverlapPolicy.SKIP)
            .catchup(CatchupPolicy.ONE)
            .stage(RenamedHandler.class, new Order("scheduled"))
            .apply();
    assertEquals(3, schedule.id());
    assertEquals(ScheduleKind.CRON, schedule.kind());
    assertEquals("PUT", method.get());
    assertEquals("/schedules/orders%20%2F%20daily", path.get());
    assertEquals("Skip", body.get().path("overlapPolicy").asText());
    assertEquals("One", body.get().path("catchupPolicy").asText());
    assertFalse(body.get().path("definition").has("apiKey"));
    client.schedules().getAsync("orders / daily").join();
    client.schedules().pause("orders / daily");
    assertTrue(path.get().endsWith("/pause"));
    client.schedules().resumeAsync("orders / daily").join();
    assertTrue(path.get().endsWith("/resume"));
    client.schedules().archive("orders / daily");
    assertTrue(path.get().endsWith("/archive"));
    response = "{\"schedules\":[{\"id\":3,\"status\":\"Active\"}],\"nextCursor\":\"next\"}";
    var page = client.schedules().list(ScheduleStatus.ACTIVE, "a+b", 5);
    assertEquals("/schedules?status=Active&cursor=a%2Bb&limit=5", path.get());
    assertEquals(3, page.schedules().get(0).id());
    assertTrue(page.hasNext());
    response = "{\"runs\":[{\"id\":10,\"pipelineId\":42,\"outcome\":\"Created\"}]}";
    assertEquals(42, client.schedules().history("orders").runs().get(0).pipelineId());
    response = "{\"runId\":10,\"pipelineId\":42,\"trigger\":\"Manual\"}";
    assertEquals(
        42, client.schedules().triggerAsync("orders", new Order("manual")).join().pipelineId());
    assertEquals("manual", body.get().path("input").path("id").asText());
  }

  @Test
  void typedAppendApproveRejectAndCancellationDoNotExposeJson() {
    response =
        "{\"stages\":[{\"id\":101,\"pipelineId\":42,\"name\":\"Record\",\"status\":\"Pending\"}]}";
    var added = client.pipelines().append(42, StageDefinition.of(RecordOrder.class));
    assertEquals(101, added.stages().get(0).id());
    assertEquals(
        "orders.record", body.get().path("stages").get(0).path("stageHandlerName").asText());
    response = "{}";
    client.stages().approve(101);
    assertEquals("/stages/101/resume", path.get());
    assertTrue(body.get().path("approved").asBoolean());
    client.stages().rejectAsync(101, "Not allowed").join();
    assertFalse(body.get().path("approved").asBoolean());
    assertEquals("Not allowed", body.get().path("rejectionReason").asText());
    assertThrows(IllegalArgumentException.class, () -> client.stages().reject(101, ""));
    client.pipelines().cancel(42);
    assertEquals("/pipelines/42/cancel", path.get());
  }

  @Test
  void malformedIdsAndUnknownStatusesAreNotSilentlyMisread() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new PipelineResponse(Json.object().put("status", "Completed")));
    assertThrows(
        IllegalArgumentException.class, () -> new PipelineResponse(Json.object().put("id", "42")));
    var nextVersion =
        new PipelineResponse(
            Json.object().put("id", 42).put("status", "FutureState").put("isTerminal", true));
    assertEquals(PipelineStatus.UNKNOWN, nextVersion.status());
    assertEquals("FutureState", nextVersion.statusName());
    assertTrue(nextVersion.isTerminal());
    assertTrue(
        new PipelineResponse(Json.object().put("id", 42).put("status", "Canceled")).isTerminal());
  }

  @Test
  void typedResponseDecodesContextAndProvidesTypedStageAccess() {
    var data = Json.object().put("id", 42).put("status", "Completed");
    data.putArray("pipelineContextItems").add(StageContext.encode("order", new Order("A"), false));
    data.putArray("stages")
        .add(Json.object().put("id", 101).put("status", "Completed").put("attempt", 2));
    var result = new PipelineResponse(data);
    assertEquals(new Order("A"), result.context("order", Order.class));
    assertEquals(2, result.stages().get(0).attempt());
    assertTrue(result.stages().get(0).isTerminal());
  }

  @Test
  void borrowedClientOwnershipAndCloseAreExplicit() {
    client.close();
    assertThrows(IllegalStateException.class, () -> client.pipeline("closed"));
    assertEquals(12, api.getPipeline(12).path("id").asInt());
  }

  @Test
  void namedAsyncAndTypedMappingPropagateCancellation() {
    try (var fake = new ControlledApi();
        var facade = new PipelogiqClient(fake)) {
      var request = facade.pipelines().getAsync(1);
      assertTrue(request.cancel(true));
      assertTrue(fake.pending.isCancelled());
      fake.pending = new CompletableFuture<>();
      var next = facade.schedules().pauseAsync("daily");
      facade.close();
      assertTrue(next.isCancelled());
      assertTrue(fake.pending.isCancelled());
    }
  }

  @Test
  void completionWaitStopsAtTerminalAndUnderstandsLegacyCancellation() {
    try (var fake = new ControlledApi();
        var facade = new PipelogiqClient(fake)) {
      fake.responder =
          count ->
              CompletableFuture.completedFuture(
                  Json.object().put("id", 1).put("status", count < 2 ? "Running" : "Canceled"));
      var done =
          facade.pipelines().waitForCompletion(1, Duration.ofSeconds(2), Duration.ofMillis(5));
      assertEquals(PipelineStatus.CANCELLED, done.status());
      assertEquals(2, fake.calls.get());
    }
  }

  @Test
  void malformedTerminalFieldFailsTheWaitImmediatelyInsteadOfTimingOut() throws Exception {
    try (var fake = new ControlledApi();
        var facade = new PipelogiqClient(fake)) {
      fake.responder =
          count ->
              CompletableFuture.completedFuture(
                  Json.object()
                      .put("id", 1)
                      .put("status", "Running")
                      .put("isTerminal", "not-a-boolean"));
      var wait = facade.pipelines().waitForCompletionAsync(1, Duration.ofSeconds(30));
      ExecutionException error =
          assertThrows(ExecutionException.class, () -> wait.get(1, TimeUnit.SECONDS));
      assertInstanceOf(IllegalArgumentException.class, error.getCause());
      assertTrue(error.getCause().getMessage().contains("isTerminal"));
      assertEquals(1, fake.calls.get());
    }
  }

  @Test
  void completionWaitDeadlineCancelsRequestWithoutCancellingPipeline() {
    try (var fake = new ControlledApi();
        var facade = new PipelogiqClient(fake)) {
      var wait = facade.pipelines().waitForCompletionAsync(1, Duration.ofMillis(80));
      CompletionException error = assertThrows(CompletionException.class, wait::join);
      assertInstanceOf(PipelineWaitTimeoutException.class, error.getCause());
      assertTrue(fake.pending.isCancelled());
      assertEquals("GET", fake.lastMethod);
      assertEquals("pipelines/1", fake.lastPath);
      assertTrue(fake.lastTimeout.compareTo(Duration.ofMillis(80)) <= 0);
      assertEquals(1, fake.calls.get());
    }
  }

  @Test
  void cancellingAWaitAndInterruptingASyncWaitCancelTheirHttpRequest() throws Exception {
    try (var fake = new ControlledApi();
        var facade = new PipelogiqClient(fake)) {
      var wait = facade.pipelines().waitForCompletionAsync(1, Duration.ofSeconds(2));
      wait.cancel(true);
      assertTrue(fake.pending.isCancelled());
      fake.pending = new CompletableFuture<>();
      fake.entered = new CountDownLatch(1);
      AtomicBoolean cancelled = new AtomicBoolean(), interruptPreserved = new AtomicBoolean();
      Thread thread =
          new Thread(
              () -> {
                try {
                  facade.pipelines().waitForCompletion(1, Duration.ofSeconds(5));
                } catch (CancellationException expected) {
                  cancelled.set(true);
                  interruptPreserved.set(Thread.currentThread().isInterrupted());
                }
              });
      thread.start();
      assertTrue(fake.entered.await(1, TimeUnit.SECONDS));
      thread.interrupt();
      thread.join(1000);
      assertFalse(thread.isAlive());
      assertTrue(cancelled.get());
      assertTrue(interruptPreserved.get());
      assertTrue(fake.pending.isCancelled());
    }
  }

  static final class ControlledApi extends PipelogiqApiClient {
    volatile CompletableFuture<JsonNode> pending = new CompletableFuture<>();
    volatile CountDownLatch entered = new CountDownLatch(1);
    final AtomicInteger calls = new AtomicInteger();
    volatile java.util.function.IntFunction<CompletableFuture<JsonNode>> responder;
    volatile String lastMethod, lastPath;
    volatile Duration lastTimeout;

    ControlledApi() {
      super(PipelogiqOptions.builder().apiKey("fixture-key").build());
    }

    @Override
    public CompletableFuture<JsonNode> requestAsync(
        String method, String path, Object body, Duration timeout, Map<String, String> headers) {
      lastMethod = method;
      lastPath = path;
      lastTimeout = timeout;
      int count = calls.incrementAndGet();
      entered.countDown();
      return responder == null ? pending : responder.apply(count);
    }
  }
}
