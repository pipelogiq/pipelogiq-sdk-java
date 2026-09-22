package io.pipelogiq.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PipelogiqConfigTest {
  @TempDir Path directory;

  @Test
  void minimalYamlAndEnvironmentOverrides() throws Exception {
    Path file = directory.resolve("pipelogiq.yml");
    Files.writeString(
        file,
        """
        pipelogiq:
          api-url: ${PIPELOGIQ_API_URL:http://localhost:8081}
          api-key: ${SECRET}
          worker-name: orders
          api-timeout: 15s
        """);
    var config =
        PipelogiqConfig.load(
            file.toString(), Map.of("SECRET", "fixture", "PIPELOGIQ_MAX_CONCURRENCY", "8"));
    assertEquals(PipelogiqConfig.Transport.HTTP, config.transport());
    assertEquals("fixture", config.options().apiKey());
    assertEquals("orders", config.options().workerName());
    assertEquals(8, config.options().maxConcurrency());
    assertEquals(Duration.ofSeconds(15), config.options().apiTimeout());
    assertFalse(config.toString().contains("fixture"));
  }

  @Test
  void configOnlyTransportSwitchAndExpertBroker() {
    var config =
        PipelogiqConfig.from(
            Map.of("api-key", "fixture", "transport", "amqp", "amqp", Map.of("url", "${BROKER}")),
            Map.of("BROKER", "amqp://guest:guest@localhost/"));
    assertEquals(PipelogiqConfig.Transport.AMQP, config.transport());
    assertEquals("amqp://guest:guest@localhost/", config.options().rabbitMqUrl());
    assertFalse(config.toString().contains("guest"));
  }

  @Test
  void explicitBrokerEnvironmentOverrideDoesNotResolveUnusedYamlPlaceholder() {
    var config =
        PipelogiqConfig.from(
            Map.of(
                "api-key",
                "fixture",
                "transport",
                "amqp",
                "amqp",
                Map.of("url", "${UNAVAILABLE_YAML_BROKER}")),
            Map.of("PIPELOGIQ_RABBITMQ_URL", "amqp://localhost/overridden"));
    assertEquals("amqp://localhost/overridden", config.options().rabbitMqUrl());
  }

  @Test
  void invalidSettingsFailWithoutCredentialsInDiagnostic() throws Exception {
    for (var settings :
        java.util.List.of(
            Map.of("transport", "auto"),
            Map.of("max-concurrency", "0"),
            Map.of("startup-timeout", "0s"),
            Map.of("maxConcurrencyTypo", "4"),
            Map.of("amqp", Map.of("typo", "fixture")),
            Map.of("api-url", "http://secret fixture@localhost"))) {
      var values = new java.util.HashMap<String, Object>(settings);
      values.put("api-key", "fixture-secret");
      var error =
          assertThrows(
              IllegalArgumentException.class, () -> PipelogiqConfig.from(values, Map.of()));
      assertFalse(error.toString().contains("fixture"));
    }
    Path file = directory.resolve("broken.yml");
    Files.writeString(file, "pipelogiq:\n  api-key: [fixture-secret\n");
    var error =
        assertThrows(
            IllegalArgumentException.class, () -> PipelogiqConfig.load(file.toString(), Map.of()));
    assertFalse(error.toString().contains("fixture-secret"));
    assertNull(error.getCause());
  }

  @Test
  void rejectsDuplicatePropertiesAndMissingVariables() throws Exception {
    Path file = directory.resolve("duplicate.yml");
    Files.writeString(file, "pipelogiq:\n  api-key: first\n  api-key: second\n");
    assertThrows(
        IllegalArgumentException.class, () -> PipelogiqConfig.load(file.toString(), Map.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> PipelogiqConfig.from(Map.of("api-key", "${MISSING}"), Map.of()));
    assertThrows(
        IllegalArgumentException.class,
        () -> PipelogiqConfig.load(directory.resolve("missing.yml").toString(), Map.of()));
  }
}
