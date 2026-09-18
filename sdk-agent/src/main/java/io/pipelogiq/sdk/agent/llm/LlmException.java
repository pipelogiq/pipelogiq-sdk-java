package io.pipelogiq.sdk.agent.llm;

/** HTTP provider failure. Credentials and request bodies are deliberately excluded. */
public final class LlmException extends RuntimeException {
  private final int statusCode;
  private final String body;

  public LlmException(Provider provider, int statusCode, String body) {
    super(provider + " request failed with HTTP " + statusCode);
    this.statusCode = statusCode;
    this.body = body;
  }

  public int statusCode() {
    return statusCode;
  }

  public String body() {
    return body;
  }

  public boolean rateLimited() {
    return statusCode == 429;
  }

  public boolean invalidRequest() {
    return statusCode == 400
        || statusCode == 401
        || statusCode == 403
        || statusCode == 404
        || statusCode == 422;
  }
}
