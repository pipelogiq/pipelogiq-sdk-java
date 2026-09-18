package io.pipelogiq.sdk.postgres;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.agent.model.ConversationTurn;
import io.pipelogiq.sdk.core.Json;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.sql.DataSource;
import org.postgresql.ds.PGSimpleDataSource;

final class PostgresStoreSupport {
  private PostgresStoreSupport() {}

  static DataSource dataSource(String url, String user, String password) {
    if (url == null || url.isBlank() || !url.startsWith("jdbc:postgresql:"))
      throw new IllegalArgumentException("A PostgreSQL JDBC URL is required");
    var ds = new PGSimpleDataSource();
    ds.setURL(url);
    if (user != null) ds.setUser(user);
    if (password != null) ds.setPassword(password);
    return ds;
  }

  static String namespace(String prefix) {
    if (prefix != null && prefix.isBlank())
      throw new IllegalArgumentException("keyPrefix must not be blank");
    return prefix == null ? "" : prefix.length() + ":" + prefix + ":";
  }

  static Duration ttl(Duration value) {
    if (value == null || value.isZero() || value.isNegative())
      throw new IllegalArgumentException("sessionTtl must be positive");
    return value;
  }

  static void schema(DataSource source, String sql) {
    try (Connection connection = source.getConnection();
        var command = connection.createStatement()) {
      command.execute(sql);
    } catch (SQLException e) {
      throw new PostgresStoreException("initialize its schema", e);
    }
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

  static List<ConversationTurn> history(String value) {
    try {
      JsonNode root = Json.MAPPER.readTree(value);
      if (root.isNull()) return null;
      if (!root.isArray())
        throw new IllegalArgumentException("Session history must be a JSON array");
      var result = new ArrayList<ConversationTurn>();
      for (var node : root) {
        var approved = field(node, "Approved");
        result.add(
            new ConversationTurn(
                text(node, "Type"),
                text(node, "ToolName"),
                text(node, "Content"),
                approved == null || approved.isNull() ? null : approved.booleanValue()));
      }
      return result;
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("Invalid stored agent JSON", e);
    }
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

  private static JsonNode field(JsonNode node, String name) {
    var fields = node.fields();
    while (fields.hasNext()) {
      var e = fields.next();
      if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
    }
    return null;
  }

  private static String text(JsonNode node, String name) {
    var value = field(node, name);
    return value == null || value.isNull() ? null : value.asText();
  }
}
