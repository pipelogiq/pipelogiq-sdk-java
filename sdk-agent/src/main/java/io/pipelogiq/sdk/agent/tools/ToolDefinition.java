package io.pipelogiq.sdk.agent.tools;

import java.util.*;

public final class ToolDefinition {
  public String name,
      description,
      httpMethod = "GET",
      targetApiName,
      baseUrl,
      urlTemplate = "",
      progressMessage;
  public Map<String, ToolParam> params = new LinkedHashMap<>();
  public List<String> queryParams = new ArrayList<>(), pathParams = new ArrayList<>();
  public Map<String, String> bodyParams = new LinkedHashMap<>();
  public Object bodyExample, responseExample;
  public Boolean isMutating;
  public Map<String, String> staticHeaders = new LinkedHashMap<>(),
      headerTemplates = new LinkedHashMap<>();
  public AuthHeader authentication;

  public ToolDefinition() {}

  public ToolDefinition(String name, String description) {
    this.name = name;
    this.description = description;
  }

  public ToolDefinition http(String method, String url) {
    httpMethod = method.toUpperCase(Locale.ROOT);
    urlTemplate = url;
    return this;
  }

  public ToolDefinition target(String name) {
    targetApiName = name;
    return this;
  }

  public ToolDefinition param(String name, ToolParam value) {
    params.put(name, value);
    return this;
  }

  public ToolDefinition mutating(boolean value) {
    isMutating = value;
    return this;
  }

  public boolean mutating() {
    return isMutating != null
        ? isMutating
        : Set.of("POST", "PUT", "PATCH", "DELETE").contains(httpMethod.toUpperCase(Locale.ROOT));
  }
}
