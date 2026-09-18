package io.pipelogiq.sdk.agent;

import io.pipelogiq.sdk.core.execution.StageContext;
import java.net.http.*;
import java.util.concurrent.*;

/** Connects cooperative stage cancellation to Java HTTP requests. */
public final class HttpSupport {
  private HttpSupport() {}

  public static HttpResponse<String> send(
      HttpClient client, HttpRequest request, StageContext context) throws Exception {
    if (context != null) context.throwIfCancelled();
    var future = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    try {
      while (true) {
        if (context != null) context.throwIfCancelled();
        try {
          return future.get(100, TimeUnit.MILLISECONDS);
        } catch (TimeoutException ignored) {
        }
      }
    } catch (InterruptedException e) {
      future.cancel(true);
      Thread.currentThread().interrupt();
      throw e;
    } catch (CancellationException e) {
      future.cancel(true);
      throw e;
    } catch (ExecutionException e) {
      if (e.getCause() instanceof Exception cause) throw cause;
      throw e;
    }
  }
}
