package io.pipelogiq.sdk.spring;

import io.pipelogiq.sdk.*;
import io.pipelogiq.sdk.core.PipelogiqClient;
import io.pipelogiq.sdk.core.api.PipelogiqApiClient;
import io.pipelogiq.sdk.core.execution.*;
import org.springframework.aop.framework.autoproxy.AutoProxyUtils;
import org.springframework.aop.scope.ScopedProxyUtils;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.util.ClassUtils;

/** Discovers explicitly registered stage beans and delegates worker lifetime to Spring. */
@AutoConfiguration
@EnableConfigurationProperties(PipelogiqProperties.class)
public class PipelogiqAutoConfiguration {
  @Bean
  public static BeanFactoryPostProcessor pipelogiqStageScopeRegistration() {
    return factory -> factory.registerScope(PipelogiqStageScope.NAME, new PipelogiqStageScope());
  }

  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean
  public PipelogiqApiClient pipelogiqApiClient(PipelogiqProperties properties) {
    return new PipelogiqApiClient(properties.configuration().options());
  }

  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean
  public PipelogiqClient pipelogiqClient(PipelogiqApiClient api) {
    return new PipelogiqClient(api);
  }

  @Bean(destroyMethod = "close")
  @ConditionalOnMissingBean
  @ConditionalOnBean(StageHandler.class)
  @SuppressWarnings({"unchecked", "rawtypes"})
  public WorkerHandle pipelogiqWorker(
      PipelogiqProperties properties,
      PipelogiqApiClient api,
      ConfigurableApplicationContext context) {
    var factory = context.getBeanFactory();
    var scope = (PipelogiqStageScope) factory.getRegisteredScope(PipelogiqStageScope.NAME);
    WorkerBuilder builder = Pipelogiq.worker().config(properties.configuration()).apiClient(api);
    String[] names = factory.getBeanNamesForType(StageHandler.class, true, false);
    for (String name : names) {
      if (ScopedProxyUtils.isScopedTarget(name)) continue;
      String targetName = ScopedProxyUtils.getTargetBeanName(name);
      String metadataName = factory.containsBeanDefinition(targetName) ? targetName : name;
      Class<?> type = AutoProxyUtils.determineTargetClass(factory, metadataName);
      if (type == null)
        throw new IllegalArgumentException("Cannot determine Pipelogiq stage bean type: " + name);
      type = ClassUtils.getUserClass(type);
      StageDescriptor.of(type); // Validate names and input types before opening a connection.
      Class<?> handlerType = type;
      builder.configure(
          worker ->
              worker
                  .registry()
                  .registerScoped(
                      (Class) handlerType,
                      () -> {
                        AutoCloseable invocation = scope.open();
                        try {
                          var handler = (StageHandler) factory.getBean(name);
                          return StageScope.scoped(
                              handler,
                              () -> {
                                try (invocation) {
                                  if (factory.isPrototype(name)) factory.destroyBean(name, handler);
                                }
                              });
                        } catch (RuntimeException | Error error) {
                          try {
                            invocation.close();
                          } catch (Exception cleanup) {
                            error.addSuppressed(cleanup);
                          }
                          throw error;
                        }
                      }));
    }
    return builder.build();
  }

  @Bean
  @ConditionalOnBean(WorkerHandle.class)
  public PipelogiqWorkerLifecycle pipelogiqWorkerLifecycle(
      WorkerHandle worker, PipelogiqProperties properties) {
    return new PipelogiqWorkerLifecycle(worker, properties.getAutoStartup());
  }
}
