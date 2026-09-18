package io.pipelogiq.sdk.agent.tools;

import java.util.*;

/**
 * Mutable definition configured before starting the worker; nested object/array validation is
 * recursive.
 */
public final class ToolParam {
  public String in = "body",
      description = "",
      type = "string",
      format,
      example,
      itemsType,
      itemsDescription;
  public boolean required = true;
  public List<String> enumValues = List.of();
  public Map<String, ToolParam> properties = new LinkedHashMap<>(),
      itemsProperties = new LinkedHashMap<>();

  public ToolParam() {}

  public ToolParam(String in, String type, boolean required) {
    this.in = in;
    this.type = type;
    this.required = required;
  }

  public ToolParam description(String value) {
    description = value;
    return this;
  }

  public ToolParam format(String value) {
    format = value;
    return this;
  }

  public ToolParam property(String name, ToolParam value) {
    properties.put(name, value);
    return this;
  }
}
