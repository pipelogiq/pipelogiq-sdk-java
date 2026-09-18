package io.pipelogiq.sdk.agent.tools;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.pipelogiq.sdk.agent.HttpSupport;
import io.pipelogiq.sdk.core.Json;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** Imports OpenAPI 3.x / Swagger 2 JSON or YAML. Local references and allOf are supported. */
public final class OpenApiToolLoader {
  private OpenApiToolLoader() {}

  public static final class Options {
    public Set<String> includeOperations = new TreeSet<>(String.CASE_INSENSITIVE_ORDER),
        excludeOperations = new TreeSet<>(String.CASE_INSENSITIVE_ORDER),
        includeTags = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    public List<String> excludePathPrefixes = new ArrayList<>();
    public Set<String> mutatingMethods = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    public Options() {
      mutatingMethods.addAll(Set.of("POST", "PUT", "PATCH", "DELETE"));
    }

    public int maxExampleDepth = 3;
    public String targetApiName;
    public Map<String, String> specFetchHeaders = new LinkedHashMap<>();
    public Duration timeout = Duration.ofSeconds(60);
  }

  public static List<ToolDefinition> load(String urlOrPath) throws Exception {
    return load(urlOrPath, new Options(), HttpClient.newHttpClient());
  }

  public static List<ToolDefinition> load(String urlOrPath, Options options, HttpClient client)
      throws Exception {
    String source;
    if (urlOrPath.startsWith("http://") || urlOrPath.startsWith("https://")) {
      var request = HttpRequest.newBuilder(URI.create(urlOrPath)).timeout(options.timeout).GET();
      options.specFetchHeaders.forEach(request::header);
      var response = HttpSupport.send(client, request.build(), null);
      if (response.statusCode() < 200 || response.statusCode() >= 300)
        throw new IllegalStateException("OpenAPI download failed: HTTP " + response.statusCode());
      source = response.body();
    } else
      source =
          Files.readString(
              urlOrPath.startsWith("file:") ? Path.of(URI.create(urlOrPath)) : Path.of(urlOrPath));
    return parse(source, options);
  }

  public static List<ToolDefinition> parse(String source, Options options) throws Exception {
    JsonNode root = new ObjectMapper(new YAMLFactory()).readTree(source);
    if (!root.has("openapi") && !root.has("swagger"))
      throw new IllegalArgumentException("Expected OpenAPI or Swagger document");
    var tools = new ArrayList<ToolDefinition>();
    for (var paths = root.path("paths").fields(); paths.hasNext(); ) {
      var path = paths.next();
      if (options.excludePathPrefixes.stream()
          .anyMatch(
              prefix ->
                  path.getKey()
                      .toLowerCase(Locale.ROOT)
                      .startsWith(prefix.toLowerCase(Locale.ROOT)))) continue;
      JsonNode item = resolve(path.getValue(), root, 64);
      for (var operations = item.fields(); operations.hasNext(); ) {
        var operation = operations.next();
        String method = operation.getKey().toUpperCase(Locale.ROOT);
        if (!Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS", "TRACE")
            .contains(method)) continue;
        JsonNode op = operation.getValue();
        String name =
            op.path("operationId")
                .asText(
                    method.toLowerCase(Locale.ROOT)
                        + "_"
                        + path.getKey().replaceAll("[^a-zA-Z0-9]+", "_").replaceAll("^_+|_+$", ""));
        if (name.isBlank()) continue;
        if (!options.includeOperations.isEmpty() && !options.includeOperations.contains(name)
            || options.excludeOperations.contains(name)) continue;
        boolean tagMatch = options.includeTags.isEmpty();
        for (JsonNode tag : op.path("tags"))
          if (options.includeTags.contains(tag.asText())) tagMatch = true;
        if (!tagMatch) continue;
        ToolDefinition tool =
            new ToolDefinition(name, op.path("summary").asText(op.path("description").asText(name)))
                .http(method, path.getKey());
        tool.targetApiName = options.targetApiName;
        tool.isMutating = options.mutatingMethods.contains(method);
        parameters(item.path("parameters"), root, tool.params);
        parameters(op.path("parameters"), root, tool.params);
        if (op.has("requestBody")) {
          JsonNode body = resolve(op.path("requestBody"), root, 64);
          JsonNode schema = jsonSchema(body, root);
          if (schema == null)
            throw new IllegalArgumentException(
                "Only application/json object request bodies are supported; configure custom tool"
                    + " for multipart/form");
          objectBody(schema, root, tool.params, 64);
        }
        tool.bodyExample = new LinkedHashMap<String, Object>();
        @SuppressWarnings("unchecked")
        Map<String, Object> example = (Map<String, Object>) tool.bodyExample;
        tool.params.forEach(
            (key, param) -> {
              if ("body".equals(param.in))
                example.put(key, example(param, options.maxExampleDepth));
            });
        for (var responses = op.path("responses").fields(); responses.hasNext(); ) {
          var response = responses.next();
          if (response.getKey().startsWith("2")) {
            JsonNode body = resolve(response.getValue(), root, 64);
            JsonNode schema = jsonSchema(body, root);
            if (schema != null)
              tool.responseExample = example(parameter(schema, root, 64), options.maxExampleDepth);
            break;
          }
        }
        tools.add(tool);
      }
    }
    return List.copyOf(tools);
  }

  private static void parameters(JsonNode params, JsonNode root, Map<String, ToolParam> target) {
    for (JsonNode raw : params) {
      JsonNode p = resolve(raw, root, 64);
      String name = p.path("name").asText(), location = p.path("in").asText("query");
      if (name.isBlank() || Set.of("header", "cookie").contains(location)) continue;
      JsonNode schema = p.has("schema") ? resolve(p.path("schema"), root, 64) : p;
      if ("body".equals(location)) {
        objectBody(schema, root, target, 64);
        continue;
      }
      ToolParam value = parameter(schema, root, 64);
      value.in = location;
      value.required = p.path("required").asBoolean("path".equals(location));
      value.description = p.path("description").asText(value.description);
      if (target.containsKey(name) && !target.get(name).in.equals(location))
        throw new IllegalArgumentException("Parameter name is reused across locations: " + name);
      target.put(name, value);
    }
  }

  private static JsonNode jsonSchema(JsonNode body, JsonNode root) {
    if (body.has("schema")) return resolve(body.path("schema"), root, 64);
    for (var entries = body.path("content").fields(); entries.hasNext(); ) {
      var entry = entries.next();
      if (entry.getKey().equals("application/json") || entry.getKey().endsWith("+json"))
        return entry.getValue().has("schema")
            ? resolve(entry.getValue().path("schema"), root, 64)
            : null;
    }
    return null;
  }

  private static void objectBody(
      JsonNode raw, JsonNode root, Map<String, ToolParam> target, int depth) {
    JsonNode schema = resolve(raw, root, depth);
    String type = schema.path("type").asText("object");
    if (!"object".equals(type) || schema.has("oneOf") || schema.has("anyOf"))
      throw new IllegalArgumentException(
          "Union, array, and primitive request bodies require a custom tool");
    properties(schema, root, target, depth);
  }

  private static void properties(
      JsonNode schema, JsonNode root, Map<String, ToolParam> target, int depth) {
    if (depth <= 0) throw new IllegalArgumentException("OpenAPI schema nesting exceeds 64 levels");
    Set<String> required = new HashSet<>();
    schema.path("required").forEach(n -> required.add(n.asText()));
    for (JsonNode item : schema.path("allOf"))
      properties(resolve(item, root, depth - 1), root, target, depth - 1);
    for (var props = schema.path("properties").fields(); props.hasNext(); ) {
      var p = props.next();
      ToolParam value = parameter(p.getValue(), root, depth - 1);
      value.required = required.contains(p.getKey());
      target.put(p.getKey(), value);
    }
  }

  private static ToolParam parameter(JsonNode raw, JsonNode root, int depth) {
    if (depth <= 0) throw new IllegalArgumentException("OpenAPI schema nesting exceeds 64 levels");
    JsonNode schema = resolve(raw, root, depth);
    if (schema.has("oneOf") || schema.has("anyOf"))
      throw new IllegalArgumentException("Union schemas require a custom tool");
    ToolParam p =
        new ToolParam(
            "body",
            schema
                .path("type")
                .asText(schema.has("properties") || schema.has("allOf") ? "object" : "string"),
            false);
    p.description = schema.path("description").asText("");
    p.format = schema.path("format").asText(null);
    if (schema.has("example"))
      p.example =
          schema.path("example").isTextual()
              ? schema.path("example").asText()
              : schema.path("example").toString();
    schema
        .path("enum")
        .forEach(
            n -> {
              if (p.enumValues.isEmpty()) p.enumValues = new ArrayList<>();
              p.enumValues.add(n.isTextual() ? n.asText() : n.toString());
            });
    if ("object".equals(p.type)) properties(schema, root, p.properties, depth - 1);
    if ("array".equals(p.type)) {
      ToolParam item = parameter(schema.path("items"), root, depth - 1);
      p.itemsType = item.type;
      p.itemsDescription = item.description;
      p.itemsProperties = item.properties;
    }
    return p;
  }

  private static JsonNode resolve(JsonNode value, JsonNode root, int depth) {
    Set<String> seen = new HashSet<>();
    while (value.has("$ref")) {
      if (--depth < 0) throw new IllegalArgumentException("OpenAPI reference depth exceeded");
      String ref = value.path("$ref").asText();
      if (!ref.startsWith("#/"))
        throw new IllegalArgumentException("Only local OpenAPI references are supported: " + ref);
      if (!seen.add(ref)) throw new IllegalArgumentException("Cyclic OpenAPI reference: " + ref);
      value = root.at(ref.substring(1));
      if (value.isMissingNode())
        throw new IllegalArgumentException("Missing OpenAPI reference: " + ref);
    }
    return value;
  }

  private static Object example(ToolParam p, int depth) {
    if (depth <= 0) return null;
    if (p.example != null) {
      try {
        return Json.read(p.example, Object.class);
      } catch (Exception ignored) {
        return p.example;
      }
    }
    if (p.enumValues != null && !p.enumValues.isEmpty()) return p.enumValues.get(0);
    return switch (p.type) {
      case "integer", "number" -> 0;
      case "boolean" -> false;
      case "array" -> List.of();
      case "object" -> {
        var out = new LinkedHashMap<String, Object>();
        p.properties.forEach((n, d) -> out.put(n, example(d, depth - 1)));
        yield out;
      }
      default -> "string";
    };
  }
}
