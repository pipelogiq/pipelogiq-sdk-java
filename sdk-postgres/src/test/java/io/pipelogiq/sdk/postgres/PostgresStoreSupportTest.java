package io.pipelogiq.sdk.postgres;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.model.ConversationTurn;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class PostgresStoreSupportTest {
  @Test
  void namespaceMatchesDotNetUtf16LengthsAndAvoidsDelimiterCollisions() {
    assertEquals("", PostgresStoreSupport.namespace(null));
    assertEquals("2:😀:", PostgresStoreSupport.namespace("😀"));
    assertNotEquals(
        PostgresStoreSupport.namespace("a:b") + "c", PostgresStoreSupport.namespace("a") + "b:c");
  }

  @Test
  void historyWritesNetNamesReadsBothCasingsAndNulls() {
    var history = List.of(new ConversationTurn("user", null, "value", null));
    String json = PostgresStoreSupport.history(history);
    assertTrue(json.contains("\"Type\""));
    assertEquals(history, PostgresStoreSupport.history(json));
    assertEquals(
        history,
        PostgresStoreSupport.history(
            "[{\"type\":\"user\",\"toolName\":null,\"content\":\"value\",\"approved\":null}]"));
  }

  @Test
  void validatesPrefixTtlUrlAndMalformedHistory() {
    assertThrows(IllegalArgumentException.class, () -> PostgresStoreSupport.namespace(" "));
    assertThrows(IllegalArgumentException.class, () -> PostgresStoreSupport.ttl(Duration.ZERO));
    assertThrows(
        IllegalArgumentException.class,
        () -> PostgresStoreSupport.dataSource("postgres://server", null, null));
    assertThrows(IllegalArgumentException.class, () -> PostgresStoreSupport.history("{}"));
  }

  @Test
  void literalSpacesAndCaseMatchDotNetScoring() {
    assertEquals(0.5f, PostgresStoreSupport.score("BLUE", "blue ship"));
    assertEquals(0f, PostgresStoreSupport.score("blue ship", "blue\tship"));
  }
}
