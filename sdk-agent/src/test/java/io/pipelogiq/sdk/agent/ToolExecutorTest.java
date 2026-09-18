package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.execution.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;

class ToolExecutorTest {
  private static StageContext context() {
    return new StageContext(Json.object().put("stageId", 1));
  }

  @Test
  void httpBodyQueryPathEncodingAndAuthPrecedence() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(Map.of("ok", true)))) {
      var options = new AgentOptions();
      var api = new TargetApi("main", http.url() + "/v2").auth(AuthHeader.bearer("static-token"));
      api.staticHeaders.put("X-Tenant", "old");
      options.targetApis.put("main", api);
      var tool =
          new ToolDefinition("write", "write")
              .http("POST", "/items/{id}")
              .target("main")
              .param("id", new ToolParam("path", "string", true))
              .param("q", new ToolParam("query", "string", false))
              .param("amount", new ToolParam("body", "integer", true));
      tool.headerTemplates.put("X-Tenant", "{{context:tenant}}");
      tool.authentication = AuthHeader.contextBearer("token");
      var c = context().put("tenant", "north").putSensitive("token", "dynamic-token");
      var result =
          new ToolExecutor(options, new ToolRegistry().register(tool))
              .execute(new ToolCall("write", Map.of("id", "a/b +", "q", "x&y", "amount", "42")), c);
      assertTrue(result.isSuccess());
      var request = http.requests.get(0);
      assertEquals("/v2/items/a%2Fb%20%2B?q=x%26y", request.path());
      assertEquals(42, request.body().path("amount").asInt());
      assertEquals(1, request.body().size());
      assertEquals(List.of("Bearer dynamic-token"), request.headers().get("Authorization"));
      assertEquals(List.of("north"), request.headers().get("X-tenant"));
    }
  }

  @Test
  void nativePolicySeesNormalizedParameters() throws Exception {
    var value = new AtomicReference<Object>();
    var tool =
        new ToolDefinition("n", "native").param("count", new ToolParam("body", "integer", true));
    var registry =
        new ToolRegistry()
            .register(
                tool,
                (params, c) -> {
                  value.set(params.get("count"));
                  return NativeTool.Output.success(Map.of("n", params.get("count")));
                });
    var executor =
        new ToolExecutor(new AgentOptions(), registry)
            .policy((t, p, c) -> p.get("count") instanceof Long);
    assertTrue(executor.execute(new ToolCall("n", Map.of("count", "42")), context()).isSuccess());
    assertEquals(42L, value.get());
  }

  @Test
  void deniedToolDoesNotInvokeHandler() throws Exception {
    var registry =
        new ToolRegistry()
            .register(
                new ToolDefinition("n", "native"),
                (p, c) -> {
                  fail("Denied native handler ran");
                  return null;
                });
    var result =
        new ToolExecutor(new AgentOptions(), registry)
            .policy((t, p, c) -> false)
            .execute(new ToolCall("n", Map.of()), context());
    assertEquals(403, result.statusCode());
  }

  @Test
  void referenceResolutionIsRecursiveAndPreservesTypes() {
    var c = context().put("agent:result:items", "{\"items\":[{\"id\":42}],\"flag\":true}");
    Object out =
        ToolExecutor.resolve(
            Map.of("nested", List.of("{{ref:items.items[0].id}}", "{{ref:items.flag}}")), c);
    assertEquals(Map.of("nested", List.of(42, true)), out);
  }

  @Test
  void unresolvedReferenceAndHeaderFailClosed() {
    assertThrows(
        IllegalArgumentException.class,
        () -> ToolExecutor.resolve("{{ref:missing.id}}", context()));
    assertThrows(
        IllegalArgumentException.class,
        () -> ToolExecutor.template("Bearer {{context:missing}}", context()));
  }

  @Test
  void recursiveParameterValidationRejectsUnknownOrMissingFields() {
    ToolParam object =
        new ToolParam("body", "object", true)
            .property("id", new ToolParam("body", "integer", true));
    assertThrows(
        IllegalArgumentException.class,
        () -> ToolExecutor.validate(Map.of("data", Map.of()), Map.of("data", object), "tool"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            ToolExecutor.validate(
                Map.of("data", Map.of("id", 1, "extra", true)), Map.of("data", object), "tool"));
  }

  @Test
  void enumFormatAndIntegerPrecisionAreValidated() {
    ToolParam integer = new ToolParam("body", "integer", true);
    assertThrows(
        IllegalArgumentException.class,
        () -> ToolExecutor.validate(Map.of("n", "1.2"), Map.of("n", integer), "tool"));
    ToolParam date = new ToolParam("body", "string", true).format("date");
    assertThrows(
        IllegalArgumentException.class,
        () -> ToolExecutor.validate(Map.of("n", "2025-02-30"), Map.of("n", date), "tool"));
    ToolParam en = new ToolParam();
    en.enumValues = List.of("a", "b");
    assertThrows(
        IllegalArgumentException.class,
        () -> ToolExecutor.validate(Map.of("n", "c"), Map.of("n", en), "tool"));
  }

  @Test
  void namedApiDoesNotInheritLegacyCredentials() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(Map.of()))) {
      var o = new AgentOptions();
      o.targetApiBearerToken = "must-not-leak";
      o.targetApis.put("other", new TargetApi("other", http.url()));
      var registry =
          new ToolRegistry()
              .register(new ToolDefinition("other", "other").http("GET", "/").target("other"));
      new ToolExecutor(o, registry).execute(new ToolCall("other", Map.of()), context());
      assertNull(http.requests.get(0).headers().get("Authorization"));
    }
  }

  @Test
  void cancellationAndUnknownTargetStopBeforeNetwork() throws Exception {
    var registry = new ToolRegistry().register(new ToolDefinition("x", "x").target("missing"));
    var executor = new ToolExecutor(new AgentOptions(), registry);
    assertThrows(
        IllegalArgumentException.class,
        () -> executor.execute(new ToolCall("x", Map.of()), context()));
    var c = context();
    c.cancel();
    assertThrows(
        java.util.concurrent.CancellationException.class,
        () -> executor.execute(new ToolCall("x", Map.of()), c));
  }

  @Test
  void decisionWireNumericAndPascalCaseAreCompatible() {
    Decision d = Decision.call(new ToolCall("lookup", Map.of("id", 1)));
    assertEquals(0, Json.value(d).path("action").asInt(-1));
    assertEquals(d, Json.read(Json.write(d), Decision.class));
    Decision old =
        Json.read("{\"Action\":2,\"FinalAnswer\":\"old worker answer\"}", Decision.class);
    assertEquals("done", old.action());
    assertEquals("old worker answer", old.finalAnswer());
  }
}
