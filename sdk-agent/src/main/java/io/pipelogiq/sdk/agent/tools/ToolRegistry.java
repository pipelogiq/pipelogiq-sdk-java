package io.pipelogiq.sdk.agent.tools;

import java.util.*;

public final class ToolRegistry {
  private final Map<String, ToolDefinition> tools = new LinkedHashMap<>();
  private final Map<String, NativeTool> nativeTools = new HashMap<>();

  public synchronized ToolRegistry register(ToolDefinition tool) {
    Objects.requireNonNull(tool.name, "tool.name");
    if (tool.name.isBlank()) throw new IllegalArgumentException("Tool name is empty");
    String key = tool.name.toLowerCase(Locale.ROOT);
    if (tools.containsKey(key)) throw new IllegalArgumentException("Duplicate tool: " + tool.name);
    tools.put(key, tool);
    return this;
  }

  public synchronized ToolRegistry register(ToolDefinition tool, NativeTool handler) {
    register(tool);
    nativeTools.put(tool.name.toLowerCase(Locale.ROOT), Objects.requireNonNull(handler));
    return this;
  }

  public synchronized ToolDefinition find(String name) {
    return tools.get(name.toLowerCase(Locale.ROOT));
  }

  public synchronized NativeTool nativeHandler(String name) {
    return nativeTools.get(name.toLowerCase(Locale.ROOT));
  }

  public synchronized List<ToolDefinition> all() {
    return List.copyOf(tools.values());
  }
}
