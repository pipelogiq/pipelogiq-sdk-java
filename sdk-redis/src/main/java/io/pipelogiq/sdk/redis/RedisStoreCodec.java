package io.pipelogiq.sdk.redis;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.pipelogiq.sdk.agent.model.ConversationTurn;
import io.pipelogiq.sdk.agent.model.MemoryEntry;
import io.pipelogiq.sdk.core.Json;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** The persisted protocol intentionally uses the .NET SDK's PascalCase property names. */
final class RedisStoreCodec {
  private RedisStoreCodec() {}

  static String prefix(String value) {
    if (value == null || value.isBlank())
      throw new IllegalArgumentException("keyPrefix must not be blank");
    return value;
  }

  static long millis(Duration ttl) {
    if (ttl == null || ttl.isZero() || ttl.isNegative())
      throw new IllegalArgumentException("TTL must be positive");
    long millis = ttl.toMillis();
    return millis == 0 ? 1 : millis;
  }

  static String history(List<ConversationTurn> history) {
    var result = Json.MAPPER.createArrayNode();
    for (var turn : history) {
      var node = result.addObject();
      node.put("Type", turn.type());
      node.put("ToolName", turn.toolName());
      node.put("Content", turn.content());
      if (turn.approved() == null) node.putNull("Approved");
      else node.put("Approved", turn.approved());
    }
    return result.toString();
  }

  static List<ConversationTurn> history(String json) {
    JsonNode root = parse(json);
    if (root.isNull()) return null;
    if (!root.isArray()) throw new IllegalArgumentException("Session history must be a JSON array");
    var result = new ArrayList<ConversationTurn>();
    for (var node : root) {
      var approved = field(node, "Approved");
      result.add(
          new ConversationTurn(
              string(node, "Type"),
              string(node, "ToolName"),
              string(node, "Content"),
              approved == null || approved.isNull() ? null : approved.booleanValue()));
    }
    return result;
  }

  static String memory(MemoryEntry entry) {
    ObjectNode node = Json.object();
    node.put("Id", entry.id());
    node.put("SessionId", entry.sessionId());
    node.put("Category", entry.category());
    node.put("Content", entry.content());
    node.put("StoredAt", entry.storedAt().toString());
    node.put("RelevanceScore", entry.relevanceScore());
    return node.toString();
  }

  static MemoryEntry memory(String json) {
    JsonNode node = parse(json);
    if (node.isNull()) return null;
    JsonNode score = field(node, "RelevanceScore");
    return new MemoryEntry(
        string(node, "Id"),
        string(node, "SessionId"),
        string(node, "Category"),
        string(node, "Content"),
        Instant.parse(string(node, "StoredAt")),
        score == null ? 0 : score.floatValue());
  }

  static float score(String content, String query) {
    String[] words =
        java.util.Arrays.stream(query.split(" "))
            .map(String::trim)
            .filter(s -> !s.isEmpty())
            .toArray(String[]::new);
    if (words.length == 0) return 0;
    String lower = content.toLowerCase(Locale.ROOT);
    long hits =
        java.util.Arrays.stream(words)
            .filter(word -> lower.contains(word.toLowerCase(Locale.ROOT)))
            .count();
    return (float) hits / words.length;
  }

  private static JsonNode parse(String json) {
    try {
      return Json.MAPPER.readTree(json);
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("Invalid stored agent JSON", e);
    }
  }

  private static JsonNode field(JsonNode node, String name) {
    var fields = node.fields();
    while (fields.hasNext()) {
      var entry = fields.next();
      if (entry.getKey().equalsIgnoreCase(name)) return entry.getValue();
    }
    return null;
  }

  private static String string(JsonNode node, String name) {
    JsonNode value = field(node, name);
    return value == null || value.isNull() ? null : value.asText();
  }
}
