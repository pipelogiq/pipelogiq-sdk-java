package io.pipelogiq.sdk.core.execution;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.PipelogiqOptions;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class StageRegistrationTest {
  public record Order(String id) {}

  @Stage("ValidateOrder")
  public static final class RenamedHandler implements StageHandler<Order>, AutoCloseable {
    static final AtomicInteger constructed = new AtomicInteger();
    static final AtomicInteger closed = new AtomicInteger();

    public RenamedHandler() {
      constructed.incrementAndGet();
    }

    public StageResult execute(Order order, StageContext context) {
      return StageResult.success(order.id());
    }

    public void close() {
      closed.incrementAndGet();
    }
  }

  public abstract static class GenericBase<T> implements StageHandler<List<T>> {}

  public abstract static class Middle<T> extends GenericBase<T> {}

  public static final class OrderBatch extends Middle<Order> {
    public StageResult execute(List<Order> orders, StageContext context) {
      return StageResult.success(orders.get(0).id());
    }
  }

  public static final class RecordOrder implements NoInputStageHandler {
    public StageResult execute(StageContext context) {
      return StageResult.success(context.require("order", Order.class).id());
    }
  }

  @Stage("ValidateOrder")
  public static final class ConflictingHandler implements NoInputStageHandler {
    public StageResult execute(StageContext context) {
      return StageResult.success("duplicate");
    }
  }

  public static final class Unresolved<T> implements StageHandler<T> {
    public StageResult execute(T input, StageContext context) {
      return StageResult.success("unresolved");
    }
  }

  @SuppressWarnings("rawtypes")
  public static final class RawHandler implements StageHandler {
    public StageResult execute(Object input, StageContext context) {
      return StageResult.success("raw");
    }
  }

  @Stage(" ")
  public static final class BlankName implements NoInputStageHandler {
    public StageResult execute(StageContext context) {
      return StageResult.success("bad name");
    }
  }

  public static final class DependsOnService implements NoInputStageHandler, AutoCloseable {
    private final String value;
    private int closed;

    public DependsOnService(String value) {
      this.value = value;
    }

    public StageResult execute(StageContext context) {
      return StageResult.success(value);
    }

    public void close() {
      closed++;
    }
  }

  @Test
  void annotationPreservesWireNameAndClassRegistrationOwnsEachInvocation() {
    RenamedHandler.constructed.set(0);
    RenamedHandler.closed.set(0);
    var descriptor = StageDescriptor.of(RenamedHandler.class);
    assertEquals("ValidateOrder", descriptor.name());
    assertEquals(Order.class, descriptor.inputType().getRawClass());
    var registry = new HandlerRegistry().register(RenamedHandler.class);
    assertEquals(0, RenamedHandler.constructed.get());
    var request = dispatch("ValidateOrder", new Order("123"));
    assertEquals("123", registry.execute(request).path("result").asText());
    assertTrue(registry.execute(request).path("isSuccess").asBoolean());
    assertEquals(2, RenamedHandler.constructed.get());
    assertEquals(2, RenamedHandler.closed.get());
  }

  @Test
  void inheritedGenericInputRetainsNestedElementType() {
    var type = StageDescriptor.of(OrderBatch.class).inputType();
    assertEquals(List.class, type.getRawClass());
    assertEquals(Order.class, type.getContentType().getRawClass());
    var result = new HandlerRegistry().register(OrderBatch.class)
        .execute(dispatch("OrderBatch", List.of(new Order("batch"))));
    assertTrue(result.path("isSuccess").asBoolean());
    assertEquals("batch", result.path("result").asText());
  }

  @Test
  void noInputHandlerNeedsNoVoidParameterAndRequiresTypedContext() {
    var request = dispatch("RecordOrder", null);
    request.putArray("contextItems").add(StageContext.encode("order", new Order("context"), false));
    var registry = new HandlerRegistry().stages(RecordOrder.class);
    assertEquals(Void.class, StageDescriptor.of(RecordOrder.class).inputType().getRawClass());
    assertEquals("context", registry.execute(request).path("result").asText());
    assertTrue(new HandlerRegistry().registerInstance("event", ctx -> StageResult.success("event"))
        .execute(dispatch("event", null)).path("isSuccess").asBoolean());
  }

  @Test
  void rejectsInvalidMetadataConstructorsAndDuplicateNamesBeforeStarting() {
    assertThrows(IllegalArgumentException.class, () -> StageDescriptor.of(RawHandler.class));
    assertThrows(IllegalArgumentException.class, () -> StageDescriptor.of(Unresolved.class));
    assertThrows(IllegalArgumentException.class, () -> StageDescriptor.of(BlankName.class));
    assertThrows(IllegalArgumentException.class, () -> StageDescriptor.of(String.class));
    assertThrows(IllegalArgumentException.class,
        () -> new HandlerRegistry().register(DependsOnService.class));
    var registry = new HandlerRegistry().register(RenamedHandler.class);
    assertThrows(IllegalArgumentException.class, () -> registry.register(ConflictingHandler.class));
    assertEquals(Set.of("ValidateOrder"), registry.names());
    assertThrows(IllegalArgumentException.class,
        () -> registry.registerInstance("ValidateOrder", ctx -> StageResult.success("bad")));
  }

  @Test
  void factoriesCanInjectDependenciesWhileInstancesRemainCallerOwned() {
    List<DependsOnService> created = new ArrayList<>();
    var registry = new HandlerRegistry().register(DependsOnService.class, () -> {
      var handler = new DependsOnService("injected");
      created.add(handler);
      return handler;
    });
    assertEquals("injected", registry.execute(dispatch("DependsOnService", null))
        .path("result").asText());
    registry.execute(dispatch("DependsOnService", null));
    assertEquals(2, created.size());
    assertTrue(created.stream().allMatch(handler -> handler.closed == 1));
    var shared = new DependsOnService("singleton");
    var sharedRegistry = new HandlerRegistry().registerInstance(DependsOnService.class, shared);
    sharedRegistry.execute(dispatch("DependsOnService", null));
    assertEquals(0, shared.closed);
  }

  @Test
  void explicitScopeDisposesDependencyGraphOnceWithoutDoubleClosingHandler() {
    AtomicInteger scopes = new AtomicInteger();
    var handler = new DependsOnService("scope");
    var registry = new HandlerRegistry().registerScoped(DependsOnService.class,
        () -> StageScope.scoped(handler, () -> {
          scopes.incrementAndGet();
          handler.close();
        }));
    assertTrue(registry.execute(dispatch("DependsOnService", null)).path("isSuccess").asBoolean());
    assertEquals(1, scopes.get());
    assertEquals(1, handler.closed);
  }

  @Test
  void scopeCloseFailureIsSuppressedWithoutReplacingOriginalHandlerFailure() {
    IOException failure = new IOException("Database unavailable: password=private-value");
    IllegalStateException cleanup = new IllegalStateException("private cleanup details");
    var registry = new HandlerRegistry().registerScoped("failure", Void.class,
        () -> StageScope.scoped((input, context) -> { throw failure; }, () -> { throw cleanup; }));
    var result = registry.execute(dispatch("failure", null));
    assertEquals("TRANSPORT_UNAVAILABLE", result.path("errorCode").asText());
    assertArrayEquals(new Throwable[] {cleanup}, failure.getSuppressed());
    assertFalse(result.toString().contains("private-value"));
    assertFalse(result.toString().contains("private cleanup details"));
    assertTrue(result.path("logs").toString().contains("Database unavailable: password=[REDACTED]"));
  }

  @Test
  void requiredContextDistinguishesAbsentNullAndIncompatibleValues() {
    var registry = new HandlerRegistry().register(RecordOrder.class);
    var missing = registry.execute(dispatch("RecordOrder", null));
    assertEquals("MISSING_REQUIRED_DATA", missing.path("errorCode").asText());
    assertFalse(missing.path("retryable").asBoolean());
    var request = dispatch("RecordOrder", null);
    request.putArray("contextItems").add(StageContext.encode("order", null, false));
    assertEquals("MISSING_REQUIRED_DATA", registry.execute(request).path("errorCode").asText());
    request.putArray("contextItems").add(StageContext.encode("order", "secret invalid input", true));
    var invalid = registry.execute(request);
    assertEquals("VALIDATION_ERROR", invalid.path("errorCode").asText());
    assertFalse(invalid.toString().contains("secret"));
    var badInput = new HandlerRegistry().register(RenamedHandler.class)
        .execute(dispatch("ValidateOrder", "bad input"));
    assertEquals("VALIDATION_ERROR", badInput.path("errorCode").asText());
  }

  @Test
  void genericContextAndExplicitGenericFactoryRetainRecordElements() {
    var request = dispatch("batch", List.of(new Order("input")));
    request.putArray("contextItems").add(StageContext.encode("orders", List.of(new Order("context")), false));
    var registry = new HandlerRegistry().register("batch", new TypeReference<List<Order>>() {},
        () -> (orders, context) -> StageResult.success(orders.get(0).id() + ":"
            + context.require("orders", new TypeReference<List<Order>>() {}).get(0).id()));
    assertEquals("input:context", registry.execute(request).path("result").asText());
  }

  @Test
  void executionContextsBorrowOneSharedApplicationClient() {
    var options = PipelogiqOptions.builder().apiKey("fixture-key").build();
    try (var api = new PipelogiqApiClient(options); var client = new PipelogiqClient(api)) {
      var registry = new HandlerRegistry(client).registerInstance("client", context -> {
        assertSame(client, context.pipelogiq());
        return StageResult.success("client");
      });
      assertTrue(registry.execute(dispatch("client", null)).path("isSuccess").asBoolean());
      assertTrue(registry.execute(dispatch("client", null)).path("isSuccess").asBoolean());
      assertThrows(IllegalStateException.class, () -> new StageContext(dispatch("isolated", null)).pipelogiq());
    }
  }

  private static ObjectNode dispatch(String name, Object input) {
    ObjectNode node = Json.object().put("pipelineId", 7).put("stageId", 8)
        .put("stageHandlerName", name);
    if (input != null) node.put("input", Json.write(input));
    return node;
  }
}
