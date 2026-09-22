package io.pipelogiq.sdk.agent.tools;

import java.util.*;

public final class ToolRegistry {
  private final Map<String, ToolDefinition> tools = new LinkedHashMap<>();
  private final Map<String, NativeTool> nativeTools = new HashMap<>();

  /** Registers a collection atomically, rejecting duplicate names before changing this registry. */
  public synchronized ToolRegistry registerAll(Collection<ToolDefinition> definitions) {
    var names = new HashSet<>(tools.keySet());
    for (var tool : definitions) {
      Objects.requireNonNull(tool, "tool");
      Objects.requireNonNull(tool.name, "tool.name");
      if (tool.name.isBlank()) throw new IllegalArgumentException("Tool name is empty");
      if (!names.add(tool.name.toLowerCase(Locale.ROOT)))
        throw new IllegalArgumentException("Duplicate tool: " + tool.name);
    }
    definitions.forEach(this::register);
    return this;
  }

  /** Loads and registers OpenAPI definitions before the worker starts. */
  public ToolRegistry openApi(String urlOrPath) throws Exception {
    return registerAll(OpenApiToolLoader.load(urlOrPath));
  }

  public ToolRegistry openApi(
      String urlOrPath, OpenApiToolLoader.Options options, java.net.http.HttpClient client)
      throws Exception {
    return registerAll(OpenApiToolLoader.load(urlOrPath, options, client));
  }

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
