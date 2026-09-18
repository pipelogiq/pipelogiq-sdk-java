package io.pipelogiq.sdk.agent;

import java.util.Map;

@FunctionalInterface
public interface LifecycleObserver {
  void onEvent(String name, Map<String, Object> details) throws Exception;

  static LifecycleObserver composite(LifecycleObserver... observers) {
    return (name, details) -> {
      for (var observer : observers)
        try {
          observer.onEvent(name, details);
        } catch (java.util.concurrent.CancellationException | InterruptedException e) {
          throw e;
        } catch (Exception ignored) {
        }
    };
  }
}
