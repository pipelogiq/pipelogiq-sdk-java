package io.pipelogiq.sdk.agent.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.agent.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Optional long-poll listener. Starting it is explicit; simply constructing the SDK sends nothing.
 */
public final class TelegramAgentChannel implements AutoCloseable {
  private final TelegramOptions options;
  private final TelegramBotClient bot;
  private final PipelogiqApiClient api;
  private final AtomicBoolean running = new AtomicBoolean();
  private ExecutorService executor;
  private Future<?> task;

  public TelegramAgentChannel(TelegramOptions options, PipelogiqApiClient api) {
    this(options, new TelegramBotClient(options), api);
  }

  public TelegramAgentChannel(
      TelegramOptions options, TelegramBotClient bot, PipelogiqApiClient api) {
    this.options = options.validate();
    this.bot = bot;
    this.api = api;
  }

  public synchronized void start() {
    if (!running.compareAndSet(false, true))
      throw new IllegalStateException("Telegram listener already running");
    executor =
        Executors.newSingleThreadExecutor(
            r -> {
              Thread t = new Thread(r, "pipelogiq-telegram");
              t.setDaemon(true);
              return t;
            });
    task =
        executor.submit(
            () -> {
              Long offset = null;
              while (running.get() && !Thread.currentThread().isInterrupted()) {
                try {
                  for (JsonNode update : bot.getUpdates(offset)) {
                    offset = update.path("update_id").asLong() + 1;
                    try {
                      handleUpdate(update);
                    } catch (InterruptedException ex) {
                      Thread.currentThread().interrupt();
                      return;
                    } catch (Exception ex) {
                      long chat = update.path("message").path("chat").path("id").asLong();
                      if (chat != 0)
                        try {
                          bot.sendMessage(
                              chat,
                              "Request failed while processing the message. Check worker logs and"
                                  + " try again.",
                              null);
                        } catch (Exception ignored) {
                        }
                    }
                  }
                } catch (InterruptedException ex) {
                  Thread.currentThread().interrupt();
                  return;
                } catch (Exception ex) {
                  try {
                    Thread.sleep(2000);
                  } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                  }
                }
              }
            });
  }

  @Override
  public synchronized void close() {
    running.set(false);
    if (task != null) task.cancel(true);
    if (executor != null) executor.shutdownNow();
  }

  public void handleUpdate(JsonNode update) throws Exception {
    JsonNode message = update.path("message");
    if (!message.has("chat") || message.path("from").path("is_bot").asBoolean()) return;
    long chat = message.path("chat").path("id").asLong();
    if (!options.allowedChatIds.isEmpty() && !options.allowedChatIds.contains(chat)) return;
    String text = message.path("text").asText("").trim();
    if (text.startsWith("/")) {
      command(message, text);
      return;
    }
    var attachments = new ArrayList<Attachment>();
    String caption = message.path("caption").asText("").trim();
    if (message.path("photo").isArray() && !message.path("photo").isEmpty()) {
      JsonNode photo = message.path("photo").get(message.path("photo").size() - 1);
      attachment(photo, "image/jpeg", null, attachments);
      text = caption.isBlank() ? "What is in this image?" : caption;
    } else if (message.has("document")) {
      JsonNode file = message.path("document");
      String name = file.path("file_name").asText("document");
      attachment(
          file, file.path("mime_type").asText("application/octet-stream"), name, attachments);
      text = caption.isBlank() ? "Process the attached file: " + name : caption;
    } else if (message.has("voice") || message.has("audio")) {
      boolean voice = message.has("voice");
      JsonNode file = message.path(voice ? "voice" : "audio");
      text =
          voice
              ? "[Voice message, " + file.path("duration").asInt() + " sec]"
              : "[Audio file: "
                  + file.path("file_name").asText("audio")
                  + ", "
                  + file.path("duration").asInt()
                  + " sec]";
      if (options.voiceTranscriber != null
          && file.path("file_size").asLong() <= options.maxFileSizeBytes) {
        try {
          String transcript =
              options.voiceTranscriber.transcribe(
                  bot.downloadFile(file.path("file_id").asText()),
                  file.path("mime_type").asText(voice ? "audio/ogg" : "audio/mpeg"));
          if (transcript != null && !transcript.isBlank())
            text = caption.isBlank() ? transcript : caption + "\n" + transcript;
        } catch (InterruptedException ex) {
          throw ex;
        } catch (Exception ignored) {
        }
      }
    } else if (text.isBlank()) text = caption;
    if (text.isBlank() && attachments.isEmpty()) return;
    long user = message.path("from").path("id").asLong();
    String username = message.path("from").path("username").asText(Long.toString(user));
    OrchestratorInput input =
        new OrchestratorInput(
            text, "tg:" + chat, username, ReplyTarget.telegram(chat), attachments, null);
    var pipeline =
        AgentPipeline.create(input, api)
            .addLabel("channel", "telegram")
            .addLabel("agent", "true")
            .addContextItem("telegramChatId", chat)
            .addContextItem("telegramMessageId", message.path("message_id").asLong())
            .addContextItem("telegramUserId", user);
    if (message.path("from").has("username")) pipeline.addContextItem("telegramUsername", username);
    // Stable update identity prevents duplicate deliveries from creating duplicate pipelines.
    pipeline
        .withIdempotencyKey("telegram:" + chat + ":" + message.path("message_id").asLong())
        .send();
  }

  private void attachment(JsonNode file, String mime, String name, List<Attachment> target)
      throws Exception {
    if (file.path("file_size").asLong() > options.maxFileSizeBytes) return;
    try {
      byte[] bytes = bot.downloadFile(file.path("file_id").asText());
      target.add(
          new Attachment(
              Attachment.typeFromMediaType(mime),
              mime,
              Base64.getEncoder().encodeToString(bytes),
              name));
    } catch (InterruptedException ex) {
      throw ex;
    } catch (Exception ignored) {
    }
  }

  private void command(JsonNode message, String text) throws Exception {
    long chat = message.path("chat").path("id").asLong();
    String[] parts = text.split("\\s+", 2);
    String command = parts[0].split("@", 2)[0].toLowerCase(Locale.ROOT);
    String args = parts.length == 1 ? "" : parts[1].trim();
    if (Set.of("/start", "/help").contains(command)) {
      bot.sendMessage(
          chat,
          "Send a message to start an agent pipeline.\n"
              + "/approve <pipelineId>:<stageId>\n"
              + "/reject <pipelineId>:<stageId> <reason>\n"
              + "/help",
          null);
      return;
    }
    if (!Set.of("/approve", "/reject").contains(command)) {
      bot.sendMessage(chat, "Unknown command. Use /help.", null);
      return;
    }
    boolean approved = command.equals("/approve");
    String[] reject = args.split("\\s+", 2);
    String ref = approved ? args : reject[0];
    String reason = approved ? null : reject.length > 1 ? reject[1].trim() : "";
    if (!ref.matches("[1-9][0-9]*:[1-9][0-9]*") || !approved && reason.isBlank()) {
      bot.sendMessage(
          chat,
          "Usage: " + command + " <pipelineId>:<stageId>" + (approved ? "" : " <reason>"),
          null);
      return;
    }
    long pipeline, stage;
    try {
      String[] ids = ref.split(":");
      pipeline = Long.parseLong(ids[0]);
      stage = Long.parseLong(ids[1]);
    } catch (NumberFormatException ex) {
      bot.sendMessage(chat, "Invalid pipeline or stage reference.", null);
      return;
    }
    try {
      JsonNode response = api.getPipeline(pipeline);
      if (!canApprove(response, pipeline, stage, chat, message.path("from").path("id").asLong())) {
        bot.sendMessage(
            chat, "This approval request is unavailable or belongs to another user or chat.", null);
        return;
      }
      api.resumeStage(stage, approved, reason);
      bot.sendMessage(chat, (approved ? "Approved" : "Rejected") + " stage " + stage + ".", null);
    } catch (ApiException ex) {
      if (ex.statusCode() != 409) throw ex;
      bot.sendMessage(
          chat,
          "Stage "
              + stage
              + " is no longer waiting for approval or was already resumed with another decision.",
          null);
    }
  }

  public static boolean canApprove(
      JsonNode pipeline, long pipelineId, long stageId, long chatId, long userId) {
    if (pipeline.path("id").asLong() != pipelineId || userId <= 0) return false;
    JsonNode match = null;
    for (JsonNode stage : pipeline.path("stages"))
      if (stage.path("id").asLong() == stageId) {
        if (match != null) return false;
        match = stage;
      }
    if (match == null
        || match.path("pipelineId").asLong() != pipelineId
        || !AgentConstants.CONFIRMATION_HANDLER_NAME.equals(match.path("stageHandlerName").asText())
        || !Set.of(
                "WaitingForApproval", "waiting_for_approval", "AwaitingApproval", "WaitingApproval")
            .contains(match.path("status").asText())) return false;
    JsonNode route = context(pipeline, AgentConstants.REPLY_TARGET),
        chat = context(pipeline, "telegramChatId"),
        user = context(pipeline, "telegramUserId");
    if (route == null || chat == null || user == null) return false;
    try {
      ReplyTarget target = Json.MAPPER.convertValue(route, ReplyTarget.class);
      return Set.of("telegram", "tg").contains(target.channel().toLowerCase(Locale.ROOT))
          && Long.parseLong(target.address()) == chatId
          && chat.asLong() == chatId
          && user.asLong() == userId;
    } catch (Exception ex) {
      return false;
    }
  }

  private static JsonNode context(JsonNode pipeline, String name) {
    JsonNode found = null;
    for (JsonNode item : pipeline.path("pipelineContextItems"))
      if (name.equalsIgnoreCase(item.path("key").asText())) {
        if (found != null
            || item.path("isSensitive").asBoolean()
            || item.path("isDeleted").asBoolean()) return null;
        try {
          found = Json.MAPPER.readTree(item.path("value").asText());
        } catch (Exception ex) {
          return null;
        }
      }
    return found;
  }
}
