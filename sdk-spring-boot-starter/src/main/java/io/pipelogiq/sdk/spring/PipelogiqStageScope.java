package io.pipelogiq.sdk.spring;

import java.util.*;
import org.springframework.beans.factory.ObjectFactory;
import org.springframework.beans.factory.config.Scope;

/** Per-execution Spring scope. Apply @Scope("pipelogiq-stage") to stages or dependencies. */
public final class PipelogiqStageScope implements Scope {
  public static final String NAME = "pipelogiq-stage";
  private final ThreadLocal<Invocation> current = new ThreadLocal<>();

  public AutoCloseable open() {
    Invocation previous = current.get();
    Invocation invocation = new Invocation();
    current.set(invocation);
    return () -> {
      if (current.get() != invocation)
        throw new IllegalStateException("Stage scopes must close in order on the executing thread");
      try {
        invocation.close();
      } finally {
        if (previous == null) current.remove();
        else current.set(previous);
      }
    };
  }

  private Invocation invocation() {
    Invocation value = current.get();
    if (value == null)
      throw new IllegalStateException(
          "Pipelogiq stage scope is only available during stage execution");
    return value;
  }

  @Override
  public Object get(String name, ObjectFactory<?> factory) {
    Invocation invocation = invocation();
    Object bean = invocation.beans.get(name);
    if (bean == null) {
      bean = factory.getObject();
      invocation.beans.put(name, bean);
    }
    return bean;
  }

  @Override
  public Object remove(String name) {
    Invocation invocation = invocation();
    invocation.callbacks.remove(name);
    return invocation.beans.remove(name);
  }

  @Override
  public void registerDestructionCallback(String name, Runnable callback) {
    invocation().callbacks.put(name, callback);
  }

  @Override
  public Object resolveContextualObject(String key) {
    return null;
  }

  @Override
  public String getConversationId() {
    return current.get() == null ? null : current.get().id;
  }

  private static final class Invocation {
    final String id = UUID.randomUUID().toString();
    final Map<String, Object> beans = new LinkedHashMap<>();
    final Map<String, Runnable> callbacks = new LinkedHashMap<>();

    void close() {
      RuntimeException failure = null;
      var reverse = new ArrayList<>(callbacks.values());
      Collections.reverse(reverse);
      for (Runnable callback : reverse)
        try {
          callback.run();
        } catch (RuntimeException error) {
          if (failure == null) failure = error;
          else failure.addSuppressed(error);
        }
      callbacks.clear();
      beans.clear();
      if (failure != null) throw failure;
    }
  }
}
