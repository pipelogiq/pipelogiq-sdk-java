package io.pipelogiq.sdk.agent.model;

public record Attachment(String type, String mediaType, String base64Data, String fileName) {
  public static String typeFromMediaType(String mime) {
    return mime.toLowerCase(java.util.Locale.ROOT).startsWith("image/")
        ? "image"
        : mime.toLowerCase(java.util.Locale.ROOT).startsWith("audio/") ? "audio" : "document";
  }
}
