package io.pipelogiq.sdk.agent.telegram;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.agent.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.util.*;

/** Telegram API and notification channel. Token values are excluded from exception messages. */
public final class TelegramBotClient implements NotificationChannel {
  private final TelegramOptions options;
  private final HttpClient http;

  public TelegramBotClient(TelegramOptions options) {
    this(options, HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build());
  }

  public TelegramBotClient(TelegramOptions options, HttpClient http) {
    this.options = options.validate();
    this.http = http;
  }

  public JsonNode getUpdates(Long offset) throws Exception {
    var request = Json.object().put("timeout", options.pollTimeoutSeconds);
    request.set("allowed_updates", Json.value(List.of("message")));
    if (offset != null) request.put("offset", offset);
    return call("getUpdates", request, null);
  }

  public void sendMessage(long chatId, String text, StageContext context) throws Exception {
    for (String chunk : splitMessage(text, 3500))
      call("sendMessage", Map.of("chat_id", chatId, "text", chunk), context);
  }

  @Override
  public void send(ReplyTarget target, Notification notification, StageContext context)
      throws Exception {
    long chatId = Long.parseLong(target.address());
    String text = notification.message();
    if ("confirmation_required".equals(notification.type())
        && notification.confirmationStageId() != null
        && notification.pipelineId() != null) {
      String ref = notification.pipelineId() + ":" + notification.confirmationStageId();
      text += "\n\nApprove: /approve " + ref + "\nReject: /reject " + ref + " <reason>";
    }
    sendMessage(chatId, text, context);
  }

  public byte[] downloadFile(String fileId) throws Exception {
    JsonNode file = call("getFile", Map.of("file_id", fileId), null);
    String path = file.path("file_path").asText();
    if (path.isBlank() || path.startsWith("/") || Arrays.asList(path.split("/")).contains(".."))
      throw new IllegalArgumentException("Invalid Telegram file path");
    if (file.path("file_size").asLong() > options.maxFileSizeBytes)
      throw new IllegalArgumentException("Telegram attachment exceeds maximum size");
    var request =
        HttpRequest.newBuilder(URI.create(base() + "/file/bot" + options.botToken + "/" + path))
            .timeout(options.requestTimeout)
            .GET()
            .build();
    HttpResponse<InputStream> response =
        http.send(request, HttpResponse.BodyHandlers.ofInputStream());
    try (InputStream stream = response.body()) {
      if (response.statusCode() < 200 || response.statusCode() >= 300)
        throw new IOException("Telegram file download failed: HTTP " + response.statusCode());
      byte[] bytes = stream.readNBytes((int) options.maxFileSizeBytes + 1);
      if (bytes.length > options.maxFileSizeBytes)
        throw new IllegalArgumentException("Telegram attachment exceeds maximum size");
      return bytes;
    }
  }

  private JsonNode call(String operation, Object body, StageContext context) throws Exception {
    var request =
        HttpRequest.newBuilder(URI.create(base() + "/bot" + options.botToken + "/" + operation))
            .timeout(options.requestTimeout)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(Json.write(body)))
            .build();
    var response = HttpSupport.send(http, request, context);
    if (response.statusCode() < 200 || response.statusCode() >= 300)
      throw new IOException("Telegram " + operation + " failed: HTTP " + response.statusCode());
    JsonNode payload = Json.MAPPER.readTree(response.body());
    if (!payload.path("ok").asBoolean())
      throw new IOException("Telegram " + operation + " returned a non-ok response");
    return payload.path("result");
  }

  private String base() {
    return options.apiBaseUrl.replaceAll("/+$", "");
  }

  public static List<String> splitMessage(String text, int max) {
    if (max < 2) throw new IllegalArgumentException("Chunk limit must be at least 2");
    if (text == null || text.isBlank()) return List.of();
    String remaining = text.replace("\r\n", "\n");
    var out = new ArrayList<String>();
    while (remaining.length() > max) {
      int split = remaining.lastIndexOf('\n', max);
      if (split <= 0) split = max;
      if (Character.isHighSurrogate(remaining.charAt(split - 1))) split--;
      out.add(remaining.substring(0, split));
      remaining = remaining.substring(split).replaceFirst("^\\n+", "");
    }
    if (!remaining.isEmpty()) out.add(remaining);
    return out;
  }
}
