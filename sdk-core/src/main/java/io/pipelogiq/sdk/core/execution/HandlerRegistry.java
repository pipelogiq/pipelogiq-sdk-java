package io.pipelogiq.sdk.core.execution;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.TraceContext;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.net.http.HttpTimeoutException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Handler factories own each invocation; registered instances remain caller-owned. */
public final class HandlerRegistry {
  private record Registration<T>(JavaType inputType, StageScopeFactory<T> factory) {}

  private final Map<String, Registration<?>> handlers = new LinkedHashMap<>();
  private final PipelogiqClient client;
  private boolean frozen;

  public HandlerRegistry() {
    this(null);
  }

  /** The client remains caller-owned and is shared by all execution contexts. */
  public HandlerRegistry(PipelogiqClient client) {
    this.client = client;
  }

  /** Creates a fresh handler with its public no-argument constructor for every invocation. */
  public <T> HandlerRegistry register(Class<? extends StageHandler<T>> handlerType) {
    Objects.requireNonNull(handlerType, "handlerType");
    if (handlerType.isInterface()
        || Modifier.isAbstract(handlerType.getModifiers())
        || !Modifier.isPublic(handlerType.getModifiers()))
      throw new IllegalArgumentException("Handler must be a public concrete class.");
    final Constructor<? extends StageHandler<T>> constructor;
    try {
      constructor = handlerType.getConstructor();
    } catch (NoSuchMethodException ex) {
      throw new IllegalArgumentException(
          "Handler needs a public no-argument constructor; use a factory for dependencies.", ex);
    }
    return registerScoped(handlerType, () -> StageScope.owned(construct(constructor)));
  }

  /** Registers several no-argument handlers, resolving each stable name and generic input type. */
  public HandlerRegistry stages(Class<?>... handlerTypes) {
    Objects.requireNonNull(handlerTypes, "handlerTypes");
    for (Class<?> handlerType : handlerTypes) registerClass(handlerType);
    return this;
  }

  @SuppressWarnings({"rawtypes", "unchecked"})
  private void registerClass(Class<?> handlerType) {
    StageDescriptor.of(handlerType);
    register((Class) handlerType);
  }

  /** Owns the fresh handler returned by the factory, including its AutoCloseable lifecycle. */
  public <T> HandlerRegistry register(
      Class<? extends StageHandler<T>> handlerType, Supplier<? extends StageHandler<T>> factory) {
    Objects.requireNonNull(factory, "factory");
    return registerScoped(handlerType, () -> StageScope.owned(factory.get()));
  }

  /** A container adapter can provide and dispose a complete per-invocation dependency scope. */
  public synchronized <T> HandlerRegistry registerScoped(
      Class<? extends StageHandler<T>> handlerType, StageScopeFactory<T> factory) {
    StageDescriptor descriptor = StageDescriptor.of(handlerType);
    add(
        descriptor.name(),
        new Registration<>(descriptor.inputType(), Objects.requireNonNull(factory)));
    return this;
  }

  private static <T> StageHandler<T> construct(
      Constructor<? extends StageHandler<T>> constructor) throws Exception {
    try {
      return constructor.newInstance();
    } catch (InvocationTargetException ex) {
      if (ex.getCause() instanceof Exception cause) throw cause;
      if (ex.getCause() instanceof Error cause) throw cause;
      throw ex;
    }
  }

  public synchronized <T> HandlerRegistry register(
      String name, Class<T> inputType, Supplier<? extends StageHandler<T>> factory) {
    Objects.requireNonNull(factory, "factory");
    return registerScoped(name, inputType, () -> StageScope.owned(factory.get()));
  }

  public synchronized <T> HandlerRegistry register(
      String name, TypeReference<T> inputType, Supplier<? extends StageHandler<T>> factory) {
    Objects.requireNonNull(factory, "factory");
    add(
        name,
        new Registration<>(
            Json.MAPPER.constructType(Objects.requireNonNull(inputType)),
            () -> StageScope.owned(factory.get())));
    return this;
  }

  public synchronized <T> HandlerRegistry registerScoped(
      String name, Class<T> inputType, StageScopeFactory<T> factory) {
    add(
        name,
        new Registration<>(
            Json.MAPPER.constructType(Objects.requireNonNull(inputType)),
            Objects.requireNonNull(factory)));
    return this;
  }

  public synchronized <T> HandlerRegistry registerInstance(
      String name, Class<T> inputType, StageHandler<T> handler) {
    Objects.requireNonNull(handler);
    add(
        name,
        new Registration<>(
            Json.MAPPER.constructType(Objects.requireNonNull(inputType)),
            () -> StageScope.borrowed(handler)));
    return this;
  }

  public synchronized <T> HandlerRegistry registerInstance(
      Class<? extends StageHandler<T>> handlerType, StageHandler<T> handler) {
    Objects.requireNonNull(handler, "handler");
    StageDescriptor descriptor = StageDescriptor.of(handlerType);
    add(
        descriptor.name(),
        new Registration<>(descriptor.inputType(), () -> StageScope.borrowed(handler)));
    return this;
  }

  public HandlerRegistry register(String name, Supplier<? extends NoInputStageHandler> factory) {
    return register(name, Void.class, factory);
  }

  public HandlerRegistry registerInstance(String name, NoInputStageHandler handler) {
    return registerInstance(name, Void.class, handler);
  }

  private void add(String name, Registration<?> registration) {
    if (frozen) throw new IllegalStateException("Register handlers before starting the worker.");
    if (name == null || name.isBlank())
      throw new IllegalArgumentException("Handler name is required.");
    if (handlers.putIfAbsent(name, registration) != null)
      throw new IllegalArgumentException("Stage handler name is already registered: " + name);
  }

  public synchronized Set<String> names() {
    return Collections.unmodifiableSet(new LinkedHashSet<>(handlers.keySet()));
  }

  public synchronized void freeze() {
    if (handlers.isEmpty()) throw new IllegalStateException("Register at least one handler.");
    frozen = true;
  }

  public synchronized void unfreeze() {
    frozen = false;
  }

  public ObjectNode execute(JsonNode dispatch) {
    return execute(dispatch, new StageContext(dispatch));
  }

  public ObjectNode execute(JsonNode dispatch, StageContext context) {
    dispatch = StageContext.normalizeDispatch(dispatch);
    context.bindClient(client);
    context.throwIfCancelled();
    Registration<?> registration;
    synchronized (this) {
      registration = handlers.get(dispatch.path("stageHandlerName").asText());
    }
    long started = System.nanoTime();
    try (TraceContext.Scope scope = context.startTrace()) {
      StageDiagnostics.started(context);
      try {
        ObjectNode result =
            (registration == null
                    ? StageResult.invalidState("Stage handler is not registered.")
                    : invoke(registration, dispatch, context))
                .toJson(context);
        if (!result.path("isSuccess").asBoolean())
          scope.recordFailure(result.path("errorCode").asText("STAGE_FAILED"));
        StageDiagnostics.finished(context, result, null, started);
        return result;
      } catch (Exception ex) {
        scope.recordError(ex);
        throw ex;
      }
    } catch (CancellationException ex) {
      StageDiagnostics.cancelled(context, ex, started);
      throw ex;
    } catch (InterruptedException ex) {
      StageDiagnostics.cancelled(context, ex, started);
      Thread.currentThread().interrupt();
      throw new CancellationException("Stage execution interrupted.");
    } catch (MissingContextDataException ex) {
      return exceptionResult(StageResult.missingRequiredData(ex.getMessage()), context, ex, started);
    } catch (InvalidContextDataException ex) {
      return exceptionResult(StageResult.validationError(ex.getMessage()), context, ex, started);
    } catch (TimeoutException | HttpTimeoutException ex) {
      return exceptionResult(StageResult.timeout("Upstream operation timed out."), context, ex, started);
    } catch (IOException ex) {
      return exceptionResult(
          StageResult.transportUnavailable("Upstream transport became unavailable."), context, ex, started);
    } catch (Exception ex) {
      return exceptionResult(
          StageResult.terminalError(
              "Stage handler failed with an unclassified exception.", "UNHANDLED_EXCEPTION"),
          context, ex, started);
    }
  }

  private ObjectNode exceptionResult(
      StageResult result, StageContext context, Throwable error, long started) {
    ObjectNode wire = result.toJson(context);
    wire.putArray("contextItems");
    StageDiagnostics.finished(context, wire, error, started);
    return wire;
  }

  private <T> StageResult invoke(
      Registration<T> registration, JsonNode dispatch, StageContext context) throws Exception {
    T input = null;
    if (!registration.inputType().hasRawClass(Void.class)) {
      try {
        JsonNode raw = dispatch.get("input");
        if (raw == null || raw.isNull()) throw new IllegalArgumentException();
        input =
            raw.isTextual()
                ? Json.MAPPER.readValue(raw.asText(), registration.inputType())
                : Json.MAPPER.convertValue(raw, registration.inputType());
        if (input == null) throw new IllegalArgumentException();
      } catch (RuntimeException | com.fasterxml.jackson.core.JsonProcessingException ex) {
        return StageResult.validationError(
            "Stage input is missing or does not match the handler input type.");
      }
    }
    try (StageScope<T> scope =
        Objects.requireNonNull(registration.factory().open(), "Handler scope factory returned null.")) {
      StageResult result =
          Objects.requireNonNull(scope.handler().execute(input, context), "Handler returned null.");
      context.throwIfCancelled();
      return result;
    }
  }
}
