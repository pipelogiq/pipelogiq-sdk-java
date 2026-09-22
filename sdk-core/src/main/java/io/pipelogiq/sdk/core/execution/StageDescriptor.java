package io.pipelogiq.sdk.core.execution;

import com.fasterxml.jackson.databind.JavaType;
import io.pipelogiq.sdk.core.Json;
import java.lang.reflect.*;
import java.util.*;

/** Resolved handler metadata. Generic input types are preserved across inherited handlers. */
public record StageDescriptor(String name, JavaType inputType) {
  public StageDescriptor {
    if (name == null || name.isBlank())
      throw new IllegalArgumentException("Stage handler name is required.");
    Objects.requireNonNull(inputType, "inputType");
  }

  public static StageDescriptor of(Class<?> handlerType) {
    Objects.requireNonNull(handlerType, "handlerType");
    if (!StageHandler.class.isAssignableFrom(handlerType))
      throw new IllegalArgumentException("Handler must implement StageHandler<T>.");
    Stage annotation = handlerType.getDeclaredAnnotation(Stage.class);
    String name = annotation == null ? handlerType.getSimpleName() : annotation.value();
    Type input = findInput(handlerType, Map.of());
    if (input == null || !resolved(input))
      throw new IllegalArgumentException(
          "Handler input type must be concrete; raw or unresolved StageHandler<T> is unsupported.");
    return new StageDescriptor(name, Json.MAPPER.getTypeFactory().constructType(input));
  }

  private static Type findInput(Type type, Map<TypeVariable<?>, Type> inherited) {
    Class<?> raw;
    Map<TypeVariable<?>, Type> bindings = new HashMap<>(inherited);
    if (type instanceof ParameterizedType parameterized) {
      raw = (Class<?>) parameterized.getRawType();
      TypeVariable<?>[] variables = raw.getTypeParameters();
      Type[] arguments = parameterized.getActualTypeArguments();
      for (int i = 0; i < variables.length; i++)
        bindings.put(variables[i], substitute(arguments[i], inherited));
    } else if (type instanceof Class<?> clazz) {
      raw = clazz;
    } else return null;
    if (raw == StageHandler.class) {
      if (!(type instanceof ParameterizedType))
        throw new IllegalArgumentException("Raw StageHandler is unsupported; declare its input type.");
      return substitute(raw.getTypeParameters()[0], bindings);
    }
    for (Type candidate : raw.getGenericInterfaces()) {
      Type found = findInput(candidate, bindings);
      if (found != null) return found;
    }
    Type parent = raw.getGenericSuperclass();
    return parent == null ? null : findInput(parent, bindings);
  }

  private static Type substitute(Type type, Map<TypeVariable<?>, Type> bindings) {
    if (type instanceof TypeVariable<?> variable) {
      Type bound = bindings.get(variable);
      return bound == null || bound == variable ? variable : substitute(bound, bindings);
    }
    if (type instanceof ParameterizedType parameterized) {
      Type[] arguments = parameterized.getActualTypeArguments();
      Type[] resolved = Arrays.stream(arguments).map(t -> substitute(t, bindings)).toArray(Type[]::new);
      Type owner = parameterized.getOwnerType();
      return new ParameterizedInput(
          parameterized.getRawType(), owner == null ? null : substitute(owner, bindings), resolved);
    }
    if (type instanceof GenericArrayType array)
      return new ArrayInput(substitute(array.getGenericComponentType(), bindings));
    return type;
  }

  private static boolean resolved(Type type) {
    if (type instanceof Class<?> clazz) return clazz.getTypeParameters().length == 0;
    if (type instanceof ParameterizedType parameterized)
      return Arrays.stream(parameterized.getActualTypeArguments()).allMatch(StageDescriptor::resolved);
    return type instanceof GenericArrayType array && resolved(array.getGenericComponentType());
  }

  private record ParameterizedInput(Type raw, Type owner, Type[] arguments)
      implements ParameterizedType {
    @Override
    public Type[] getActualTypeArguments() {
      return arguments.clone();
    }

    @Override
    public Type getRawType() {
      return raw;
    }

    @Override
    public Type getOwnerType() {
      return owner;
    }
  }

  private record ArrayInput(Type component) implements GenericArrayType {
    @Override
    public Type getGenericComponentType() {
      return component;
    }
  }
}
