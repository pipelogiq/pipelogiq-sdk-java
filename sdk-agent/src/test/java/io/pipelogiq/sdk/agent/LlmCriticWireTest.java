package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.llm.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.core.Json;
import java.math.BigDecimal;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class LlmCriticWireTest {
  @ParameterizedTest
  @EnumSource(Provider.class)
  void criticPromptUsesReadableProposalButPersistenceKeepsNumericWireActions(Provider provider)
      throws Exception {
    try (var http = new HttpFixture(request -> HttpFixture.json(LlmPlannerTest.answer(provider,
        "{\"decision\":\"approve\",\"feedback\":\"appropriate\",\"concerns\":[]}")))) {
      var options = LlmPlannerTest.options(provider, http.url());
      options.criticRoute = new Route(provider, options.model);
      var planner = new LlmPlanner(options);
      var call = new ToolCall("report_no_handler", Map.of("topic", "invoice"), "internal-result-key");
      var proposal = new Decision("call_tool", call, List.of(), "private-reasoning",
          null, "private-raw-response", new Usage("provider", "model", 1, 2, 0, 0, BigDecimal.ZERO));
      assertTrue(planner.review(new Planner.Request("Check only the selected handler"), proposal).approved());
      var prompt = http.requests.get(0).body().path("messages").path(0);
      if (provider != Provider.ANTHROPIC) prompt = http.requests.get(0).body().path("messages").path(1);
      String text = prompt.path("content").asText();
      var projected = Json.parse(text.substring(text.indexOf("Proposal: ") + "Proposal: ".length(),
          text.indexOf("\nAvailable tool definitions:")));
      assertEquals("call_tool", projected.path("action").asText());
      assertTrue(projected.path("action").isTextual());
      assertEquals("report_no_handler", projected.path("tool").asText());
      assertEquals("invoice", projected.path("params").path("topic").asText());
      for (String excluded : List.of("private-reasoning", "private-raw-response", "internal-result-key",
          "tokenUsage", "toolCall", "mutationsToConfirm")) assertFalse(text.contains(excluded));
      assertEquals(0, Json.value(proposal).path("action").asInt(-1));
      assertTrue(Json.value(proposal).path("action").isNumber());

      planner.review(new Planner.Request("Check confirmation"), Decision.confirm(List.of(call)));
      var confirmationBody = http.requests.get(1).body().path("messages");
      String confirmation = confirmationBody.path(confirmationBody.size() - 1).path("content").asText();
      assertTrue(confirmation.contains("\"action\":\"need_confirmation\""));
      assertTrue(confirmation.contains("\"mutations\":[{\"tool\":\"report_no_handler\""));
      assertFalse(confirmation.contains("internal-result-key"));
      assertEquals(1, Json.value(Decision.confirm(List.of(call))).path("action").asInt(-1));

      planner.review(new Planner.Request("Check answer"), Decision.done("Done with evidence"));
      var doneBody = http.requests.get(2).body().path("messages");
      String done = doneBody.path(doneBody.size() - 1).path("content").asText();
      assertTrue(done.contains("\"action\":\"done\",\"answer\":\"Done with evidence\""));
      assertFalse(done.contains("toolCall"));
      assertEquals(2, Json.value(Decision.done("Done with evidence")).path("action").asInt(-1));
    }
  }
}
