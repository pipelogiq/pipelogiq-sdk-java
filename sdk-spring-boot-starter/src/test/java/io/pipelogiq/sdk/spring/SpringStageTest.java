package io.pipelogiq.sdk.spring;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.WorkerHandle;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.execution.*;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;

class SpringStageTest {
  @Test
  void producerOnlyApplicationGetsTypedClientWithoutWorkerOrLifecycle() {
    try (var context = application()) {
      assertNotNull(context.getBean(PipelogiqClient.class).pipeline("producer-only"));
      assertTrue(context.getBeansOfType(WorkerHandle.class).isEmpty());
      assertTrue(context.getBeansOfType(PipelogiqWorkerLifecycle.class).isEmpty());
    }
  }

  @Test
  void springOwnsSingletonAndClosesPerExecutionDependencyScope() {
    Owned.closed.set(0);
    SingletonStage.closed.set(0);
    try (var context = new AnnotationConfigApplicationContext()) {
      context
          .getEnvironment()
          .getPropertySources()
          .addFirst(
              new MapPropertySource(
                  "fixture",
                  Map.of("pipelogiq.api-key", "fixture", "pipelogiq.auto-startup", "false")));
      context.register(Beans.class, PipelogiqAutoConfiguration.class);
      context.refresh();
      assertNotNull(context.getBean(PipelogiqClient.class));
      WorkerHandle worker = context.getBean(WorkerHandle.class);
      assertFalse(worker.isRunning());
      var registry = worker.runner().registry();
      for (int i = 0; i < 2; i++) {
        var result =
            registry.execute(
                Json.object()
                    .put("stageHandlerName", "scoped")
                    .put("pipelineId", 1)
                    .put("stageId", 2));
        assertTrue(result.path("isSuccess").asBoolean());
      }
      assertEquals(2, Owned.closed.get());
      for (int i = 0; i < 2; i++)
        assertTrue(
            registry
                .execute(Json.object().put("stageHandlerName", "singleton"))
                .path("isSuccess")
                .asBoolean());
      assertEquals(0, SingletonStage.closed.get());
    }
    assertEquals(1, SingletonStage.closed.get());
  }

  @Test
  void scopedProxiesUseTargetMetadataAndRegisterOneHandler() {
    for (Class<?> configuration : new Class<?>[] {ProxyBeans.class, InterfaceProxyBeans.class}) {
      Owned.closed.set(0);
      ProxyStage.constructed.set(0);
      try (var context = application(configuration)) {
        assertTrue(AopUtils.isAopProxy(context.getBean("proxyStage")));
        var registry = context.getBean(WorkerHandle.class).runner().registry();
        assertEquals(java.util.Set.of("proxy"), registry.names());
        assertEquals(0, ProxyStage.constructed.get());
        for (int i = 0; i < 2; i++) {
          var result = registry.execute(Json.object().put("stageHandlerName", "proxy"));
          assertTrue(result.path("isSuccess").asBoolean(), result.toString());
        }
        assertEquals(2, ProxyStage.constructed.get());
        assertEquals(2, Owned.closed.get());
      }
      assertEquals(2, Owned.closed.get());
    }
  }

  @Test
  void prototypeStageAndItsScopedDependenciesCloseOncePerInvocation() {
    Owned.closed.set(0);
    PrototypeStage.closed.set(0);
    try (var context = application(PrototypeBeans.class)) {
      var registry = context.getBean(WorkerHandle.class).runner().registry();
      for (int i = 0; i < 2; i++)
        assertTrue(
            registry
                .execute(Json.object().put("stageHandlerName", "prototype"))
                .path("isSuccess")
                .asBoolean());
      assertEquals(2, PrototypeStage.closed.get());
      assertEquals(2, Owned.closed.get());
    }
    assertEquals(2, PrototypeStage.closed.get());
    assertEquals(2, Owned.closed.get());
  }

  @Test
  void failedHandlerConstructionClosesPartiallyCreatedScope() {
    Owned.closed.set(0);
    try (var context = application(FailingBeans.class)) {
      var result =
          context
              .getBean(WorkerHandle.class)
              .runner()
              .registry()
              .execute(Json.object().put("stageHandlerName", "failure"));
      assertFalse(result.path("isSuccess").asBoolean());
      assertEquals(1, Owned.closed.get());
      assertEquals("UNHANDLED_EXCEPTION", result.path("errorCode").asText());
    }
  }

  private static AnnotationConfigApplicationContext application(Class<?>... configuration) {
    var context = new AnnotationConfigApplicationContext();
    context
        .getEnvironment()
        .getPropertySources()
        .addFirst(
            new MapPropertySource(
                "fixture",
                Map.of("pipelogiq.api-key", "fixture", "pipelogiq.auto-startup", "false")));
    if (configuration.length > 0) context.register(configuration);
    context.register(PipelogiqAutoConfiguration.class);
    try {
      context.refresh();
      return context;
    } catch (RuntimeException | Error error) {
      context.close();
      throw error;
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class Beans {
    @Bean
    @Scope(PipelogiqStageScope.NAME)
    Owned owned() {
      return new Owned();
    }

    @Bean
    @Scope(PipelogiqStageScope.NAME)
    ScopedStage scopedStage(Owned owned) {
      return new ScopedStage(owned);
    }

    @Bean
    SingletonStage singletonStage() {
      return new SingletonStage();
    }
  }

  static class Owned implements AutoCloseable {
    static final AtomicInteger closed = new AtomicInteger();

    public void close() {
      closed.incrementAndGet();
    }
  }

  @Stage("scoped")
  public static class ScopedStage implements NoInputStageHandler {
    private final Owned owned;

    ScopedStage(Owned owned) {
      this.owned = owned;
    }

    public StageResult execute(StageContext context) {
      assertNotNull(owned);
      return StageResult.success("ok");
    }
  }

  @Stage("singleton")
  public static class SingletonStage implements NoInputStageHandler, AutoCloseable {
    static final AtomicInteger closed = new AtomicInteger();

    public StageResult execute(StageContext context) {
      return StageResult.success("ok");
    }

    public void close() {
      closed.incrementAndGet();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class ProxyBeans {
    @Bean
    @Scope(PipelogiqStageScope.NAME)
    Owned owned() {
      return new Owned();
    }

    @Bean
    @Scope(value = PipelogiqStageScope.NAME, proxyMode = ScopedProxyMode.TARGET_CLASS)
    ProxyStage proxyStage(Owned owned) {
      return new ProxyStage(owned);
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class InterfaceProxyBeans {
    @Bean
    @Scope(PipelogiqStageScope.NAME)
    Owned owned() {
      return new Owned();
    }

    @Bean
    @Scope(value = PipelogiqStageScope.NAME, proxyMode = ScopedProxyMode.INTERFACES)
    ProxyStage proxyStage(Owned owned) {
      return new ProxyStage(owned);
    }
  }

  @Stage("proxy")
  public static class ProxyStage implements NoInputStageHandler {
    static final AtomicInteger constructed = new AtomicInteger();
    private final Owned owned;

    ProxyStage(Owned owned) {
      this.owned = owned;
      constructed.incrementAndGet();
    }

    public StageResult execute(StageContext context) {
      assertNotNull(owned);
      return StageResult.success("proxy");
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class PrototypeBeans {
    @Bean
    @Scope(PipelogiqStageScope.NAME)
    Owned owned() {
      return new Owned();
    }

    @Bean
    @Scope("prototype")
    PrototypeStage prototypeStage(Owned owned) {
      return new PrototypeStage(owned);
    }
  }

  @Stage("prototype")
  public static class PrototypeStage implements NoInputStageHandler, AutoCloseable {
    static final AtomicInteger closed = new AtomicInteger();
    private final Owned owned;

    PrototypeStage(Owned owned) {
      this.owned = owned;
    }

    public StageResult execute(StageContext context) {
      assertNotNull(owned);
      return StageResult.success("prototype");
    }

    public void close() {
      closed.incrementAndGet();
    }
  }

  @Configuration(proxyBeanMethods = false)
  static class FailingBeans {
    @Bean
    @Scope(PipelogiqStageScope.NAME)
    Owned owned() {
      return new Owned();
    }

    @Bean
    @Scope(PipelogiqStageScope.NAME)
    FailingStage failingStage(Owned owned) {
      throw new IllegalStateException("Construction failed after dependency resolution");
    }
  }

  @Stage("failure")
  public static class FailingStage implements NoInputStageHandler {
    public StageResult execute(StageContext context) {
      return StageResult.success("unreachable");
    }
  }
}
