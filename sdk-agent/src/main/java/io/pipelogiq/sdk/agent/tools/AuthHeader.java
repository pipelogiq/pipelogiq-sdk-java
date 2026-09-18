package io.pipelogiq.sdk.agent.tools;

public record AuthHeader(String headerName, String scheme, String value, String valueTemplate) {
  public static AuthHeader bearer(String token) {
    return new AuthHeader("Authorization", "Bearer", token, null);
  }

  public static AuthHeader contextBearer(String key) {
    return new AuthHeader("Authorization", "Bearer", null, "{{context:" + key + "}}");
  }
}
