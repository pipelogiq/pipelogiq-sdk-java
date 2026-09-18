package io.pipelogiq.sdk.agent.tools;

import java.util.*;

public final class TargetApi {
  public String name, baseUrl;
  public AuthHeader authentication;
  public Map<String, String> staticHeaders = new LinkedHashMap<>(),
      headerTemplates = new LinkedHashMap<>();

  public TargetApi(String name, String baseUrl) {
    this.name = name;
    this.baseUrl = baseUrl;
  }

  public TargetApi auth(AuthHeader value) {
    authentication = value;
    return this;
  }
}
