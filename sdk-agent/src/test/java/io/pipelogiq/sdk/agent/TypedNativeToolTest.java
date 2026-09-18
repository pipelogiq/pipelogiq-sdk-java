package io.pipelogiq.sdk.agent;

import static org.junit.jupiter.api.Assertions.*;

import io.pipelogiq.sdk.agent.tools.*;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

class TypedNativeToolTest {
  record Discount(BigDecimal price, BigDecimal percent) {}

  static final class DiscountTool extends TypedNativeTool<Discount> {
    DiscountTool() {
      super(Discount.class);
    }

    protected Output executeTyped(Discount input, StageContext context) {
      return Output.success(
          input.price().multiply(input.percent()).divide(BigDecimal.valueOf(100)));
    }
  }

  @Test
  void recordInputAcceptsNumericStringsAndCaseInsensitiveProperties() throws Exception {
    var result =
        new DiscountTool()
            .execute(Map.of("Price", "200", "PERCENT", "15"), new StageContext(Json.object()));
    assertTrue(result.isSuccess());
    assertEquals("30", result.output());
  }

  @Test
  void badInputReturnsDomainErrorAndCancellationPropagates() throws Exception {
    var context = new StageContext(Json.object());
    assertFalse(new DiscountTool().execute(Map.of("price", "not-a-number"), context).isSuccess());
    context.cancel();
    assertThrows(
        java.util.concurrent.CancellationException.class,
        () -> new DiscountTool().execute(Map.of(), context));
  }
}
