package io.pipelogiq.sdk.examples;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.HandlerRegistry;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExamplesTest {
  @Test
  void basicStagesValidateAndPassTypedOrderThroughSerializedContext() {
    var registry = new HandlerRegistry().stages(ValidateOrder.class, RecordOrder.class);
    var validated = registry.execute(Json.object().put("stageHandlerName", "ValidateOrder")
        .put("input", Json.write(new Order("sample-1", new BigDecimal("42.50")))));
    assertTrue(validated.path("isSuccess").asBoolean());
    var record = Json.object().put("stageHandlerName", "RecordOrder");
    record.set("contextItems", validated.path("contextItems"));
    var recorded = registry.execute(record);
    assertTrue(recorded.path("isSuccess").asBoolean());
    assertTrue(recorded.path("result").asText().contains("sample-1"));
    var restored = new StageContext(Json.object().set("contextItems", recorded.path("contextItems")));
    assertEquals(true, restored.require("recorded", Boolean.class));
  }

  @Test
  void invalidExampleOrdersAreBusinessValidationFailures() {
    var registry = new HandlerRegistry().register(ValidateOrder.class);
    for (var order : List.of(new Order("negative", BigDecimal.ONE.negate()),
        new Order("zero", BigDecimal.ZERO), new Order("", BigDecimal.ONE))) {
      var result = registry.execute(Json.object().put("stageHandlerName", "ValidateOrder")
          .put("input", Json.write(order)));
      assertEquals("VALIDATION_ERROR", result.path("errorCode").asText());
      assertFalse(result.path("retryable").asBoolean());
    }
  }

  @Test
  void workflowRetryRecoversAndReturnsItsDynamicAuditStage() {
    var dispatch = Json.object().put("attempt", 1);
    dispatch.putArray("contextItems").add(StageContext.encode("validatedOrder",
        new Order("advanced", BigDecimal.ONE), false));
    var context = new StageContext(dispatch);
    var first = new WorkflowExample.FetchInventory().execute(context).toJson(context);
    assertEquals("UPSTREAM_ERROR", first.path("errorCode").asText());
    assertTrue(first.path("retryable").asBoolean());
    var retryContext = new StageContext(dispatch.deepCopy().put("attempt", 2));
    var second = new WorkflowExample.FetchInventory().execute(retryContext).toJson(retryContext);
    assertTrue(second.path("isSuccess").asBoolean());
    assertTrue(retryContext.require("inventoryAvailable", Boolean.class));
    var append = new WorkflowExample.AppendAudit().execute(retryContext).toJson(retryContext);
    assertEquals("ExampleAuditOrder", append.path("appendedStages").get(0).path("stageHandlerName").asText());
  }

  @Test
  void deterministicAgentRunsActualToolWithoutCredentialsOrNetwork() {
    var result = AgentHarnessExample.runScenario();
    assertTrue(result.isSuccess(), result.errorMessage());
    assertEquals(List.of("service_status"), result.toolCallsExecuted());
    assertEquals("The service is ready.", result.finalResponse());
    assertFalse(result.stageResults().isEmpty());
  }
}
