package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.agent.telegram.*;
import io.pipelogiq.sdk.core.*;
import io.pipelogiq.sdk.core.api.*;
import io.pipelogiq.sdk.core.execution.*;
import java.util.*;
import org.junit.jupiter.api.*;

class TelegramTest {
  @Test
  void convenienceBindingConnectsOutboundRepliesWithoutStartingPolling() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(Map.of("ok", true, "result", Map.of())));
        var api = api(http.url());
        var telegram = new TelegramAgent(options(http.url()), api)) {
      var runtime =
          new AgentRuntime(
              new AgentOptions(),
              AgentRuntimeTest.NEVER,
              new io.pipelogiq.sdk.agent.tools.ToolRegistry());
      telegram.attachTo(runtime);
      assertTrue(http.requests.isEmpty(), "Construction and attachment must not make requests");
      var context =
          new StageContext(Json.object().put("pipelineId", 1).put("stageId", 2))
              .put(AgentConstants.SESSION_ID, "tg:42")
              .put(AgentConstants.ORIGINAL_MESSAGE, "hi")
              .put(AgentConstants.REPLY_TARGET, ReplyTarget.telegram(42))
              .put("agent:directAnswer", "Hello");
      runtime.respond(context);
      assertEquals(1, http.requests.size());
      assertTrue(http.requests.get(0).path().endsWith("/sendMessage"));
      assertEquals("Hello", http.requests.get(0).body().path("text").asText());
    }
  }

  private static ObjectNode pipeline() {
    var pipeline = Json.object().put("id", 10);
    pipeline
        .putArray("stages")
        .addObject()
        .put("id", 20)
        .put("pipelineId", 10)
        .put("stageHandlerName", AgentConstants.CONFIRMATION_HANDLER_NAME)
        .put("status", "WaitingForApproval");
    var context = pipeline.putArray("pipelineContextItems");
    context.add(StageContext.encode(AgentConstants.REPLY_TARGET, ReplyTarget.telegram(42), false));
    context.add(StageContext.encode("telegramChatId", 42, false));
    context.add(StageContext.encode("telegramUserId", 7, false));
    return pipeline;
  }

  private static ObjectNode update(String text) {
    var update = Json.object().put("update_id", 123);
    var message = update.putObject("message").put("message_id", 99).put("text", text);
    message.putObject("chat").put("id", 42);
    message.putObject("from").put("id", 7).put("is_bot", false);
    return update;
  }

  private static TelegramOptions options(String url) {
    var options = new TelegramOptions("fixture:token");
    options.apiBaseUrl = url;
    return options;
  }

  private static PipelogiqApiClient api(String url) {
    return new PipelogiqApiClient(
        PipelogiqOptions.builder().apiUrl(url).apiKey("fixture-api-key").build());
  }

  @Test
  void approvalRequiresPipelineStageChatUserAndUniqueContextBinding() {
    assertTrue(TelegramAgentChannel.canApprove(pipeline(), 10, 20, 42, 7));
    assertFalse(TelegramAgentChannel.canApprove(pipeline(), 11, 20, 42, 7));
    assertFalse(TelegramAgentChannel.canApprove(pipeline(), 10, 20, 43, 7));
    assertFalse(TelegramAgentChannel.canApprove(pipeline(), 10, 20, 42, 8));
    var duplicate = pipeline();
    ((ArrayNode) duplicate.path("pipelineContextItems"))
        .add(StageContext.encode("telegramUserId", 7, false));
    assertFalse(TelegramAgentChannel.canApprove(duplicate, 10, 20, 42, 7));
    ((ObjectNode) pipeline().path("stages").get(0)).put("status", "Completed");
  }

  @Test
  void sensitiveAndDeletedBindingsAreNotOwnershipProofs() {
    var p = pipeline();
    ((ObjectNode) p.path("pipelineContextItems").get(2)).put("isSensitive", true);
    assertFalse(TelegramAgentChannel.canApprove(p, 10, 20, 42, 7));
    p = pipeline();
    ((ObjectNode) p.path("pipelineContextItems").get(2)).put("isDeleted", true);
    assertFalse(TelegramAgentChannel.canApprove(p, 10, 20, 42, 7));
  }

  @Test
  void confirmationMessageContainsExplicitBoundReference() throws Exception {
    try (var http =
        new HttpFixture(
            r -> HttpFixture.json(Map.of("ok", true, "result", Map.of("message_id", 1))))) {
      var bot = new TelegramBotClient(options(http.url()));
      bot.send(
          ReplyTarget.telegram(42),
          new Notification("confirmation_required", "Proceed?", 20L, 10L, Map.of()),
          null);
      assertTrue(http.requests.get(0).body().path("text").asText().contains("/approve 10:20"));
      assertTrue(
          http.requests.get(0).body().path("text").asText().contains("/reject 10:20 <reason>"));
    }
  }

  @Test
  void apiNonOkFailsDeliveryInsteadOfReportingSuccess() throws Exception {
    try (var http =
        new HttpFixture(r -> HttpFixture.json(Map.of("ok", false, "description", "forbidden")))) {
      var error =
          assertThrows(
              java.io.IOException.class,
              () -> new TelegramBotClient(options(http.url())).sendMessage(42, "message", null));
      assertFalse(error.getMessage().contains("fixture:token"));
    }
  }

  @Test
  void messageSplittingPreservesEmojiAndLongText() {
    String text = "😀".repeat(2500);
    var chunks = TelegramBotClient.splitMessage(text, 3500);
    assertEquals(text, String.join("", chunks));
    assertTrue(
        chunks.stream()
            .allMatch(
                s -> s.length() <= 3500 && !Character.isHighSurrogate(s.charAt(s.length() - 1))));
  }

  @Test
  void approvalCommandChecksOwnershipBeforeResume() throws Exception {
    try (var http =
            new HttpFixture(
                r -> {
                  if (r.path().equals("/pipelines/10")) return HttpFixture.json(pipeline());
                  return HttpFixture.json(Map.of("ok", true, "result", Map.of()));
                });
        var api = api(http.url())) {
      var channel = new TelegramAgentChannel(options(http.url()), api);
      channel.handleUpdate(update("/approve 10:20"));
      assertTrue(
          http.requests.stream()
              .anyMatch(
                  r ->
                      r.path().equals("/stages/20/resume")
                          && r.body().path("approved").asBoolean()));
    }
  }

  @Test
  void rejectionRequiresReasonAndForeignChatCannotResume() throws Exception {
    try (var http =
            new HttpFixture(
                r -> {
                  if (r.path().equals("/pipelines/10")) return HttpFixture.json(pipeline());
                  return HttpFixture.json(Map.of("ok", true, "result", Map.of()));
                });
        var api = api(http.url())) {
      var channel = new TelegramAgentChannel(options(http.url()), api);
      channel.handleUpdate(update("/reject 10:20"));
      var foreign = update("/approve 10:20");
      ((ObjectNode) foreign.path("message").path("from")).put("id", 8);
      channel.handleUpdate(foreign);
      assertFalse(http.requests.stream().anyMatch(r -> r.path().contains("/resume")));
    }
  }

  @Test
  void ordinaryMessageStartsIdempotentPipelineWithImmutableBindings() throws Exception {
    try (var http =
            new HttpFixture(
                r -> HttpFixture.json(Map.of("pipeline", Map.of("id", 10), "wasExisting", false)));
        var api = api(http.url())) {
      var channel = new TelegramAgentChannel(options(http.url()), api);
      channel.handleUpdate(update("hello"));
      assertEquals("/pipelines/idempotent", http.requests.get(0).path());
      assertEquals("telegram:42:99", http.requests.get(0).body().path("idempotencyKey").asText());
      assertTrue(http.requests.get(0).raw().contains("telegramUserId"));
    }
  }

  @Test
  void allowedChatFilterAndBotFilterSendNothing() throws Exception {
    try (var http = new HttpFixture(r -> HttpFixture.json(Map.of()));
        var api = api(http.url())) {
      var options = options(http.url());
      options.allowedChatIds.add(777L);
      new TelegramAgentChannel(options, api).handleUpdate(update("hello"));
      var bot = update("hello");
      ((ObjectNode) bot.path("message").path("from")).put("is_bot", true);
      new TelegramAgentChannel(options(http.url()), api).handleUpdate(bot);
      assertTrue(http.requests.isEmpty());
    }
  }

  @Test
  void attachmentDownloadChecksActualSizeNotOnlyMetadata() throws Exception {
    try (var http =
        new HttpFixture(
            r -> {
              if (r.path().contains("getFile"))
                return HttpFixture.json(
                    Map.of("ok", true, "result", Map.of("file_path", "photos/a.jpg")));
              return new HttpFixture.Response(200, "123456789");
            })) {
      var options = options(http.url());
      options.maxFileSizeBytes = 4;
      assertThrows(
          IllegalArgumentException.class,
          () -> new TelegramBotClient(options).downloadFile("file"));
    }
  }

  @Test
  void getUpdatesIncludesOffsetAndOnlyMessages() throws Exception {
    try (var http =
        new HttpFixture(r -> HttpFixture.json(Map.of("ok", true, "result", List.of())))) {
      new TelegramBotClient(options(http.url())).getUpdates(99L);
      assertEquals(99, http.requests.get(0).body().path("offset").asLong());
      assertEquals("message", http.requests.get(0).body().path("allowed_updates").path(0).asText());
    }
  }

  @Test
  void invalidPollLimitIsRejected() {
    var o = new TelegramOptions("token");
    o.pollTimeoutSeconds = 61;
    assertThrows(IllegalArgumentException.class, () -> new TelegramBotClient(o));
  }
}
