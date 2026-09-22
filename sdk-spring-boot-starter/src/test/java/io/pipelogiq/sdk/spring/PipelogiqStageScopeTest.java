package io.pipelogiq.sdk.spring;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PipelogiqStageScopeTest {
  @Test
  void failingCleanupStillDisposesRemainingResourcesAndPreservesSuppressedFailures() {
    var scope = new PipelogiqStageScope();
    var invocation = scope.open();
    List<String> closed = new ArrayList<>();
    var dependencyFailure = new IllegalStateException("dependency cleanup");
    var handlerFailure = new IllegalStateException("handler cleanup");
    scope.registerDestructionCallback(
        "dependency",
        () -> {
          closed.add("dependency");
          throw dependencyFailure;
        });
    scope.registerDestructionCallback(
        "handler",
        () -> {
          closed.add("handler");
          throw handlerFailure;
        });
    var failure = assertThrows(IllegalStateException.class, invocation::close);
    assertSame(handlerFailure, failure);
    assertArrayEquals(new Throwable[] {dependencyFailure}, failure.getSuppressed());
    assertEquals(List.of("handler", "dependency"), closed);
    assertNull(scope.getConversationId());
    assertThrows(IllegalStateException.class, () -> scope.get("outside", Object::new));
  }

  @Test
  void nestedScopesRestoreTheirParentAndRejectOutOfOrderClose() throws Exception {
    var scope = new PipelogiqStageScope();
    var outer = scope.open();
    String parent = scope.getConversationId();
    Object outerBean = scope.get("resource", Object::new);
    var inner = scope.open();
    assertNotEquals(parent, scope.getConversationId());
    assertNotSame(outerBean, scope.get("resource", Object::new));
    assertThrows(IllegalStateException.class, outer::close);
    inner.close();
    assertEquals(parent, scope.getConversationId());
    assertSame(outerBean, scope.get("resource", Object::new));
    outer.close();
    assertNull(scope.getConversationId());
  }
}
