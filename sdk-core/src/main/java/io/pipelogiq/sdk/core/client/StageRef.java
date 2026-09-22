package io.pipelogiq.sdk.core.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JavaType;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.PipelogiqOptions;
import java.util.Map;
import java.util.Objects;

/**
 * Stable typed stage contract for producers that do not depend on worker implementation classes.
 */
public final class StageRef<T> {
  private static final Map<Class<?>, Class<?>> BOXED_INPUT_TYPES =
      Map.of(
          boolean.class, Boolean.class,
          byte.class, Byte.class,
          short.class, Short.class,
          char.class, Character.class,
          int.class, Integer.class,
          long.class, Long.class,
          float.class, Float.class,
          double.class, Double.class,
          void.class, Void.class);
  private final String name;
  private final JavaType inputType;

  private StageRef(String name, JavaType inputType) {
    this.name = PipelogiqOptions.required(name, "stage handler name").trim();
    Objects.requireNonNull(inputType);
    this.inputType =
        inputType.isPrimitive()
            ? Json.MAPPER.constructType(boxedInputClass(inputType.getRawClass()))
            : inputType;
  }

  public static <T> StageRef<T> of(String name, Class<T> inputType) {
    return new StageRef<>(name, Json.MAPPER.constructType(Objects.requireNonNull(inputType)));
  }

  public static <T> StageRef<T> of(String name, TypeReference<T> inputType) {
    return new StageRef<>(name, Json.MAPPER.constructType(Objects.requireNonNull(inputType)));
  }

  public static StageRef<Void> noInput(String name) {
    return of(name, Void.class);
  }

  public String name() {
    return name;
  }

  public JavaType inputType() {
    return inputType;
  }

  static Class<?> boxedInputClass(Class<?> type) {
    return BOXED_INPUT_TYPES.getOrDefault(type, type);
  }
}
