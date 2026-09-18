package io.pipelogiq.sdk.core.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.TraceContext;
import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Handler factories own a fresh invocation scope; registered instances remain caller-owned. */
public final class HandlerRegistry {
  private record Registration<T>(
      Class<T> inputType, Supplier<? extends StageHandler<T>> factory, boolean owned) {}

  private final Map<String, Registration<?>> handlers = new LinkedHashMap<>();
  private boolean frozen;

  public synchronized <T> HandlerRegistry register(
      String name, Class<T> inputType, Supplier<? extends StageHandler<T>> factory) {
    add(
        name,
        new Registration<>(
            Objects.requireNonNull(inputType), Objects.requireNonNull(factory), true));
    return this;
  }

  public synchronized <T> HandlerRegistry registerInstance(
      String name, Class<T> inputType, StageHandler<T> handler) {
    Objects.requireNonNull(handler);
    add(name, new Registration<>(Objects.requireNonNull(inputType), () -> handler, false));
    return this;
  }

  private void add(String name, Registration<?> registration) {
    if (frozen) throw new IllegalStateException("Register handlers before starting the worker.");
    if (name == null || name.isBlank())
      throw new IllegalArgumentException("Handler name is required.");
    handlers.put(name, registration);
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
    context.throwIfCancelled();
    Registration<?> registration;
    synchronized (this) {
      registration = handlers.get(dispatch.path("stageHandlerName").asText());
    }
    if (registration == null)
      return StageResult.invalidState("Stage handler is not registered.").toJson(context);
    context.startTrace();
    try (TraceContext.Scope scope =
        new TraceContext(context.traceparent(), context.tracestate()).makeCurrent()) {
      return invoke(registration, dispatch, context).toJson(context);
    } catch (CancellationException ex) {
      throw ex;
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new CancellationException("Stage execution interrupted.");
    } catch (TimeoutException | HttpTimeoutException ex) {
      return exceptionResult(StageResult.timeout("Upstream operation timed out."), context);
    } catch (IOException ex) {
      return exceptionResult(
          StageResult.transportUnavailable("Upstream transport became unavailable."), context);
    } catch (Exception ex) {
      context.logError(
          "Stage execution failed [exceptionType=" + ex.getClass().getSimpleName() + "]");
      return exceptionResult(
          StageResult.terminalError(
              "Stage handler failed with an unclassified exception.", "UNHANDLED_EXCEPTION"),
          context);
    }
  }

  private ObjectNode exceptionResult(StageResult result, StageContext context) {
    ObjectNode wire = result.toJson(context);
    wire.putArray("contextItems");
    return wire;
  }

  private <T> StageResult invoke(
      Registration<T> registration, JsonNode dispatch, StageContext context) throws Exception {
    T input = null;
    if (registration.inputType() != Void.class) {
      try {
        JsonNode raw = dispatch.get("input");
        if (raw == null || raw.isNull()) throw new IllegalArgumentException();
        input =
            raw.isTextual()
                ? Json.read(raw.asText(), registration.inputType())
                : Json.MAPPER.convertValue(raw, registration.inputType());
        if (input == null) throw new IllegalArgumentException();
      } catch (RuntimeException ex) {
        return StageResult.validationError(
            "Stage input is missing or does not match the handler input type.");
      }
    }
    StageHandler<T> handler =
        Objects.requireNonNull(registration.factory().get(), "Handler factory returned null.");
    try {
      StageResult result =
          Objects.requireNonNull(handler.execute(input, context), "Handler returned null.");
      context.throwIfCancelled();
      return result;
    } finally {
      if (registration.owned() && handler instanceof AutoCloseable closeable) closeable.close();
    }
  }
}
