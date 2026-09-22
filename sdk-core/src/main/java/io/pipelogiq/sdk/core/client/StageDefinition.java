package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.builders.PipelineBuilder;
import io.pipelogiq.sdk.core.builders.StageOptions;
import io.pipelogiq.sdk.core.execution.StageDescriptor;
import java.util.Objects;

/** Immutable stage definition that can be appended without constructing protocol JSON. */
public final class StageDefinition {
  private final ObjectNode value;

  private StageDefinition(ObjectNode value) {
    this.value = value.deepCopy();
  }

  /** Reads a stored definition. Most producers use the typed of/event factories instead. */
  public static StageDefinition fromJson(JsonNode value) {
    if (!(value instanceof ObjectNode object))
      throw new IllegalArgumentException("Expected a stage definition object");
    return new StageDefinition(object);
  }

  public static StageDefinition of(Class<?> handler) {
    return of(handler, null);
  }

  public static StageDefinition of(Class<?> handler, Object input) {
    return of(StageDescriptor.of(handler).name(), handler, input, null);
  }

  public static StageDefinition of(Class<?> handler, Object input, StageOptions options) {
    return of(StageDescriptor.of(handler).name(), handler, input, options);
  }

  public static StageDefinition of(
      String name, Class<?> handler, Object input, StageOptions options) {
    var descriptor = StageDescriptor.of(handler);
    validateInput(descriptor.inputType().getRawClass(), input);
    return new StageDefinition(
        PipelineBuilder.stage(name, descriptor.name(), input, options, false));
  }

  public static <T> StageDefinition of(StageRef<T> handler, T input) {
    return of(handler.name(), handler, input, null);
  }

  public static StageDefinition of(StageRef<Void> handler) {
    return of(handler, null);
  }

  public static <T> StageDefinition of(
      String name, StageRef<T> handler, T input, StageOptions options) {
    Objects.requireNonNull(handler);
    validateInput(handler.inputType().getRawClass(), input);
    return new StageDefinition(PipelineBuilder.stage(name, handler.name(), input, options, false));
  }

  public static StageDefinition event(String name, Class<?> handler) {
    var descriptor = StageDescriptor.of(handler);
    validateInput(descriptor.inputType().getRawClass(), null);
    return event(name, StageRef.noInput(descriptor.name()));
  }

  public static StageDefinition event(String name, StageRef<Void> handler) {
    return new StageDefinition(PipelineBuilder.stage(name, handler.name(), null, null, true));
  }

  private static void validateInput(Class<?> expected, Object input) {
    expected = StageRef.boxedInputClass(expected);
    if (expected == Void.class) {
      if (input != null) throw new IllegalArgumentException("This stage does not accept input");
    } else if (input == null) {
      throw new IllegalArgumentException("Stage input is required for " + expected.getSimpleName());
    } else if (!expected.isInstance(input)) {
      throw new IllegalArgumentException("Stage input must be " + expected.getTypeName());
    }
  }

  public String name() {
    return value.path("stageName").asText();
  }

  public String handlerName() {
    return value.path("stageHandlerName").asText();
  }

  public boolean isEvent() {
    return value.path("isEvent").asBoolean();
  }

  public <T> T input(Class<T> type) {
    JsonNode input = value.get("input");
    if (input == null || input.isNull()) return null;
    return input.isTextual()
        ? Json.read(input.asText(), type)
        : Json.MAPPER.convertValue(input, type);
  }

  public ObjectNode toJson() {
    return value.deepCopy();
  }
}
