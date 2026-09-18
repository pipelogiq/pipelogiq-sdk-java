package io.pipelogiq.sdk.agent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import io.pipelogiq.sdk.agent.*;
import io.pipelogiq.sdk.agent.model.*;
import io.pipelogiq.sdk.core.Json;
import io.pipelogiq.sdk.core.execution.StageContext;
import java.math.BigDecimal;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/** Executes normalized, policy-checked native or HTTP tools. */
public final class ToolExecutor {
  private final AgentOptions options;
  private final ToolRegistry registry;
  private final HttpClient http;
  private ToolPolicy policy = (tool, parameters, context) -> true;
  private static final Pattern TOKEN =
      Pattern.compile("\\{\\{(ref|context|payload):([^}]+)}}", Pattern.CASE_INSENSITIVE);

  public ToolExecutor(AgentOptions options, ToolRegistry registry) {
    this(
        options,
        registry,
        HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build());
  }

  public ToolExecutor(AgentOptions options, ToolRegistry registry, HttpClient http) {
    this.options = options;
    this.registry = registry;
    this.http = http;
  }

  public ToolExecutor policy(ToolPolicy value) {
    policy = Objects.requireNonNull(value);
    return this;
  }

  public ToolResult execute(ToolCall call, StageContext context) throws Exception {
    context.throwIfCancelled();
    ToolDefinition tool = registry.find(call.tool());
    if (tool == null) throw new IllegalArgumentException("Unknown tool: " + call.tool());
    @SuppressWarnings("unchecked")
    var resolved = (Map<String, Object>) resolve(call.params(), context);
    var params = validate(resolved, tool.params, "parameters");
    if (!policy.canExecute(tool, Collections.unmodifiableMap(params), context))
      return result(call, tool, 403, "Permission denied: " + tool.name);
    context.throwIfCancelled();
    NativeTool handler = registry.nativeHandler(call.tool());
    if (handler != null) {
      var output = handler.execute(params, context);
      context.throwIfCancelled();
      return result(
          call,
          tool,
          output.isSuccess() ? 200 : 500,
          output.isSuccess() ? output.output() : output.errorMessage());
    }
    TargetApi target = null;
    if (tool.targetApiName != null) {
      target = options.targetApis.get(tool.targetApiName);
      if (target == null)
        throw new IllegalArgumentException("Unknown target API: " + tool.targetApiName);
    }
    boolean legacy =
        target == null
            && tool.baseUrl == null
            && tool.authentication == null
            && tool.headerTemplates.isEmpty();
    String base =
        tool.baseUrl != null
            ? tool.baseUrl
            : target != null ? target.baseUrl : legacy ? options.targetApiBaseUrl : null;
    String url = tool.urlTemplate;
    var pathNames = new HashSet<>(tool.pathParams);
    Matcher paths = Pattern.compile("\\{([^}]+)}").matcher(url);
    while (paths.find()) pathNames.add(paths.group(1));
    var queryNames = new HashSet<>(tool.queryParams);
    tool.params.forEach(
        (name, def) -> {
          if ("path".equals(def.in)) pathNames.add(name);
          if ("query".equals(def.in)) queryNames.add(name);
        });
    for (String name : pathNames) {
      Object value = params.get(name);
      if (value == null || value.toString().isBlank())
        throw new IllegalArgumentException("Missing path parameter: " + name);
      url = url.replace("{" + name + "}", encode(text(value)));
    }
    boolean get =
        Set.of("GET", "DELETE", "HEAD", "OPTIONS")
            .contains(tool.httpMethod.toUpperCase(Locale.ROOT));
    var query = new ArrayList<String>();
    var body = new LinkedHashMap<String, Object>();
    for (var entry : params.entrySet()) {
      String key = entry.getKey();
      Object value = entry.getValue();
      if (queryNames.contains(key) || (tool.params.isEmpty() && get && !pathNames.contains(key))) {
        if (value != null && !text(value).isBlank())
          query.add(encode(key) + "=" + encode(text(value)));
      } else if (!pathNames.contains(key)
          && (!tool.params.containsKey(key) || "body".equals(tool.params.get(key).in)))
        body.put(key, value);
    }
    if (!query.isEmpty()) url += (url.contains("?") ? "&" : "?") + String.join("&", query);
    if (!url.matches("(?i)^https?://.*")) {
      if (base == null)
        throw new IllegalArgumentException("Tool requires an absolute URL or target base URL");
      url = base.replaceAll("/+$", "") + "/" + url.replaceAll("^/+", "");
    }
    URI uri = URI.create(url);
    if (!Set.of("http", "https").contains(uri.getScheme()))
      throw new IllegalArgumentException("Only HTTP(S) tools are supported");
    var headers = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
    var templates = new TreeMap<String, String>(String.CASE_INSENSITIVE_ORDER);
    if (legacy) headers.putAll(options.targetApiHeaders);
    if (target != null) {
      headers.putAll(target.staticHeaders);
      templates.putAll(target.headerTemplates);
    }
    headers.putAll(tool.staticHeaders);
    templates.putAll(tool.headerTemplates);
    AuthHeader auth =
        tool.authentication != null
            ? tool.authentication
            : target != null
                ? target.authentication
                : legacy && options.targetApiBearerToken != null
                    ? AuthHeader.bearer(options.targetApiBearerToken)
                    : null;
    if (auth != null) {
      String token =
          auth.valueTemplate() != null ? template(auth.valueTemplate(), context) : auth.value();
      if (token != null && !token.isBlank())
        headers.put(
            auth.headerName(),
            auth.scheme() == null || auth.scheme().isBlank() ? token : auth.scheme() + " " + token);
    }
    for (var header : templates.entrySet())
      headers.put(header.getKey(), template(header.getValue(), context));
    var request =
        HttpRequest.newBuilder(uri)
            .timeout(options.toolTimeout)
            .method(
                tool.httpMethod.toUpperCase(Locale.ROOT),
                get
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(Json.write(body)));
    if (!get) request.header("Content-Type", "application/json");
    headers.forEach(request::setHeader);
    var response = HttpSupport.send(http, request.build(), context);
    return result(call, tool, response.statusCode(), response.body());
  }

  private static ToolResult result(ToolCall call, ToolDefinition tool, int status, String body) {
    return new ToolResult(
        call.tool(),
        call.effectiveResultKey(),
        body,
        status,
        status >= 200 && status < 300,
        tool.mutating());
  }

  public static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
  }

  public static String text(Object value) {
    return value instanceof String s
        ? s
        : value instanceof Number || value instanceof Boolean
            ? value.toString()
            : Json.write(value);
  }

  public static Object resolve(Object value, StageContext context) {
    if (value instanceof JsonNode node) value = Json.MAPPER.convertValue(node, Object.class);
    if (value instanceof String s) {
      Matcher m = TOKEN.matcher(s);
      if (m.matches()) return reference(m.group(1), m.group(2), context);
      return s;
    }
    if (value instanceof Map<?, ?> map) {
      var out = new LinkedHashMap<String, Object>();
      map.forEach((k, v) -> out.put(k.toString(), resolve(v, context)));
      return out;
    }
    if (value instanceof Iterable<?> values) {
      var out = new ArrayList<Object>();
      values.forEach(v -> out.add(resolve(v, context)));
      return out;
    }
    return value;
  }

  public static String template(String template, StageContext context) {
    Matcher m = TOKEN.matcher(template);
    StringBuffer out = new StringBuffer();
    while (m.find())
      m.appendReplacement(
          out, Matcher.quoteReplacement(text(reference(m.group(1), m.group(2), context))));
    m.appendTail(out);
    return out.toString();
  }

  private static Object reference(String kind, String path, StageContext context) {
    String[] parts = path.trim().split("[.\\[\\]]+");
    Object current =
        context.get("ref".equalsIgnoreCase(kind) ? "agent:result:" + parts[0] : parts[0]);
    if (current == null)
      throw new IllegalArgumentException("Unresolved " + kind + " reference: " + path);
    if (parts.length == 1) return current;
    JsonNode node;
    try {
      node = current instanceof String s ? Json.MAPPER.readTree(s) : Json.value(current);
    } catch (Exception ex) {
      throw new IllegalArgumentException("Reference is not JSON: " + path, ex);
    }
    for (int i = 1; i < parts.length; i++) {
      node = node.isArray() ? node.path(Integer.parseInt(parts[i])) : node.path(parts[i]);
      if (node.isMissingNode() || node.isNull())
        throw new IllegalArgumentException("Unresolved reference: " + path);
    }
    return Json.MAPPER.convertValue(node, Object.class);
  }

  public static Map<String, Object> validate(
      Map<String, Object> values, Map<String, ToolParam> schema, String path) {
    if (schema == null || schema.isEmpty()) return new LinkedHashMap<>(values);
    var result = new LinkedHashMap<String, Object>();
    for (var e : values.entrySet()) {
      var def = schema.get(e.getKey());
      if (def == null)
        throw new IllegalArgumentException("Unknown parameter: " + path + "." + e.getKey());
      result.put(e.getKey(), coerce(e.getValue(), def, path + "." + e.getKey()));
    }
    schema.forEach(
        (name, def) -> {
          if (def.required && result.get(name) == null)
            throw new IllegalArgumentException("Required parameter: " + path + "." + name);
        });
    return result;
  }

  @SuppressWarnings("unchecked")
  private static Object coerce(Object value, ToolParam def, String path) {
    if (value == null) return null;
    Object normalized;
    try {
      switch (def.type.toLowerCase(Locale.ROOT)) {
        case "integer", "int32", "int64" ->
            normalized = new BigDecimal(text(value)).longValueExact();
        case "number", "float", "double", "decimal" -> normalized = new BigDecimal(text(value));
        case "boolean", "bool" -> {
          String s = text(value).toLowerCase(Locale.ROOT);
          if (!Set.of("true", "false", "1", "0", "yes", "no").contains(s))
            throw new IllegalArgumentException();
          normalized = Set.of("true", "1", "yes").contains(s);
        }
        case "object" -> {
          Map<String, Object> map =
              value instanceof String s
                  ? Json.read(s, Map.class)
                  : Json.MAPPER.convertValue(value, Map.class);
          normalized = validate(map, def.properties, path);
        }
        case "array" -> {
          List<?> list =
              value instanceof String s
                  ? Json.read(s, List.class)
                  : Json.MAPPER.convertValue(value, List.class);
          var out = new ArrayList<Object>();
          ToolParam item =
              new ToolParam("body", def.itemsType == null ? "object" : def.itemsType, false);
          item.properties = def.itemsProperties;
          for (int i = 0; i < list.size(); i++)
            out.add(coerce(list.get(i), item, path + "[" + i + "]"));
          normalized = out;
        }
        default -> {
          if (value instanceof Map || value instanceof Iterable)
            throw new IllegalArgumentException();
          normalized = text(value);
        }
      }
      if (def.enumValues != null
          && !def.enumValues.isEmpty()
          && !def.enumValues.contains(text(normalized)))
        throw new IllegalArgumentException("Value is outside enum");
      if (def.format != null && normalized instanceof String s)
        switch (def.format.toLowerCase(Locale.ROOT)) {
          case "uuid", "guid" -> UUID.fromString(s);
          case "date", "yyyy-mm-dd" -> java.time.LocalDate.parse(s);
          case "date-time" -> java.time.OffsetDateTime.parse(s);
          case "time", "hh:mm" -> java.time.LocalTime.parse(s);
          case "uri", "url" -> {
            if (!URI.create(s).isAbsolute()) throw new IllegalArgumentException();
          }
          case "email" -> {
            if (!s.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) throw new IllegalArgumentException();
          }
          default -> {}
        }
      return normalized;
    } catch (Exception ex) {
      throw new IllegalArgumentException("Invalid " + def.type + " parameter: " + path, ex);
    }
  }
}
