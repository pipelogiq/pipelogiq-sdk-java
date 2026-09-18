package io.pipelogiq.sdk.redis;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.model.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class RedisStoreCodecTest {
  @Test
  void readsDotNetPascalCaseAndJavaCamelCaseHistories() {
    var expected = new ConversationTurn("tool", "lookup", "привет", false);
    assertEquals(
        List.of(expected),
        RedisStoreCodec.history(
            "[{\"Type\":\"tool\",\"ToolName\":\"lookup\",\"Content\":\"привет\",\"Approved\":false}]"));
    assertEquals(
        List.of(expected),
        RedisStoreCodec.history(
            "[{\"type\":\"tool\",\"toolName\":\"lookup\",\"content\":\"привет\",\"approved\":false}]"));
  }

  @Test
  void writesNetNamesAndPreservesNullApproval() {
    String json =
        RedisStoreCodec.history(List.of(new ConversationTurn("user", null, "hello", null)));
    assertTrue(json.contains("\"Type\""));
    assertTrue(json.contains("\"Approved\":null"));
    assertNull(RedisStoreCodec.history(json).get(0).approved());
  }

  @Test
  void memoryRoundTripsNetTimestampAndScore() {
    var expected =
        new MemoryEntry(
            "id", "s", "fact", "blue ship", Instant.parse("2026-09-16T14:12:20.1234567Z"), 0.5f);
    assertEquals(expected, RedisStoreCodec.memory(RedisStoreCodec.memory(expected)));
  }

  @Test
  void scoringMatchesDotNetLiteralSpaceSplitting() {
    assertEquals(1f, RedisStoreCodec.score("Blue SHIP", "blue ship"));
    assertEquals(0.5f, RedisStoreCodec.score("blue", "blue missing"));
    assertEquals(0f, RedisStoreCodec.score("blue ship", "blue\tship"));
    assertEquals(0f, RedisStoreCodec.score("anything", "  "));
  }

  @Test
  void rejectsInvalidPrefixTtlAndMalformedPayload() {
    assertThrows(IllegalArgumentException.class, () -> RedisStoreCodec.prefix(" "));
    assertThrows(IllegalArgumentException.class, () -> RedisStoreCodec.millis(Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class, () -> RedisStoreCodec.millis(Duration.ofSeconds(-1)));
    assertThrows(IllegalArgumentException.class, () -> RedisStoreCodec.history("{}"));
    assertThrows(IllegalArgumentException.class, () -> RedisStoreCodec.history("broken"));
    assertEquals(1, RedisStoreCodec.millis(Duration.ofNanos(1)));
  }
}
