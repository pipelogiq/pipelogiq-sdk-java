package io.pipelogiq.sdk.core.diagnostics;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import io.pipelogiq.sdk.core.Json;
import java.util.*;
import java.util.regex.Pattern;

/** Bounded diagnostic text. Request bodies and model reasoning must never be passed here. */
public final class DiagnosticSanitizer {
  private static final int MAX_MESSAGE = 1024;
  private static final Set<String> PAYLOAD_KEYS = Set.of(
      "prompt", "messages", "body", "requestbody", "responsebody", "rawresponse",
      "request", "response", "params", "arguments", "reasoning", "chainofthought",
      "answer", "content");
  private static final Pattern SECRET_NAME = Pattern.compile(
      "(?i).*(?:api[_-]?key|token|password|passwd|secret|credential|authorization).*" );
  private static final Pattern AUTH = Pattern.compile("(?i)\\b(Bearer|Basic)\\s+[A-Za-z0-9+/=._-]+");
  private static final Pattern ASSIGNMENT = Pattern.compile(
      "(?i)([\\\"']?(?:api[_-]?key|access[_-]?token|refresh[_-]?token|token|password|passwd|secret|client[_-]?secret|authorization)[\\\"']?\\s*[:=]\\s*)(?:\\\"[^\\\"]*\\\"|'[^']*'|[^\\s,;&}]+)");
  private static final Pattern KEY = Pattern.compile("\\b(?:sk|rk|pk)-(?:proj-|ant-)?[A-Za-z0-9_-]{8,}");
  private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9.!#$%&'*+/?^_`{|}~-]+@[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)+");
  private static final Pattern URL_USERINFO = Pattern.compile("(https?://)[^\\s/@]+@", Pattern.CASE_INSENSITIVE);
  private static final Pattern PAYLOAD = Pattern.compile(
      "(?is)([\\\"']?(?:prompt|requestBody|responseBody|body|params|arguments|reasoning|chain_of_thought)[\\\"']?\\s*[:=]\\s*).*" );

  private DiagnosticSanitizer() {}

  /** Retains the explanation while masking credentials, emails, payload assignments and controls. */
  public static String message(String text) {
    return message(text, List.of());
  }

  /** Also masks exact credentials known to the caller, including custom provider credentials. */
  public static String message(String text, Collection<String> secrets) {
    if (text == null) return null;
    // Bound processing before regex matching, but well above the final displayed limit.
    String value = text.substring(0, Math.min(text.length(), 16384));
    List<String> known = new ArrayList<>(secrets);
    System.getenv().forEach((name, secret) -> {
      if (SECRET_NAME.matcher(name).matches() && secret.length() >= 4) known.add(secret);
    });
    known.sort(Comparator.nullsLast(Comparator.comparingInt(String::length).reversed()));
    for (String secret : known)
      if (secret != null && secret.length() >= 4) value = value.replace(secret, "[REDACTED]");
    value = AUTH.matcher(value).replaceAll("$1 [REDACTED]");
    value = ASSIGNMENT.matcher(value).replaceAll("$1[REDACTED]");
    value = KEY.matcher(value).replaceAll("[REDACTED]");
    value = EMAIL.matcher(value).replaceAll("[REDACTED_EMAIL]");
    value = URL_USERINFO.matcher(value).replaceAll("$1[REDACTED]@");
    value = PAYLOAD.matcher(value).replaceAll("$1[REDACTED_PAYLOAD]");
    value = value.replaceAll("[\\p{Cntrl}]", " ");
    return value.length() <= MAX_MESSAGE ? value : value.substring(0, MAX_MESSAGE) + "…[truncated]";
  }

  /** A short symbolic value only; arbitrary model prose is never treated as an identifier. */
  public static String identifier(String value) {
    if (value == null) return null;
    String clean = message(value);
    return clean.equals(value) && value.matches("[A-Za-z0-9_.$:/+-]{1,160}")
        ? value : "[REDACTED_INVALID_IDENTIFIER]";
  }

  /** Adds bounded messages and explicit metadata from a cycle-safe exception chain. */
  public static void exception(ObjectNode event, Throwable error) {
    event.put("errorMessage", exceptionMessage(error));
    var messages = event.putArray("causeMessages");
    Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
    Throwable cause = error;
    for (int depth = 0; cause != null && depth < 6 && seen.add(cause); depth++) {
      messages.add(exceptionMessage(cause));
      if (cause instanceof DiagnosticDetails details && !event.has("diagnosticDetails"))
        event.set("diagnosticDetails", Json.value(cleanValue(details.diagnosticDetails(), 0)));
      cause = cause.getCause();
    }
  }

  private static String exceptionMessage(Throwable error) {
    // Jackson conversion wrappers repeat the offending input in their messages.
    Throwable candidate = error instanceof JsonProcessingException ? error : error.getCause();
    if (candidate instanceof JsonProcessingException json) {
      String explanation = "JSON processing failed (" + json.getClass().getSimpleName() + ")";
      if (json instanceof MismatchedInputException mismatch && mismatch.getTargetType() != null)
        explanation += ": expected " + mismatch.getTargetType().getName();
      if (json.getLocation() != null && json.getLocation().getLineNr() > 0)
        explanation += " at line " + json.getLocation().getLineNr()
            + ", column " + json.getLocation().getColumnNr();
      return message(explanation);
    }
    return message(error.getMessage());
  }

  private static Object cleanValue(Object value, int depth) {
    if (depth > 4) return "[TRUNCATED]";
    if (value == null || value instanceof Boolean || value instanceof Number) return value;
    if (value instanceof Map<?, ?> map) {
      var result = new LinkedHashMap<String, Object>();
      for (var entry : map.entrySet()) {
        if (result.size() == 32) break;
        String key = identifier(String.valueOf(entry.getKey()));
        if (SECRET_NAME.matcher(key).matches()) result.put(key, "[REDACTED]");
        else if (PAYLOAD_KEYS.contains(key.replace("_", "").replace("-", "").toLowerCase(Locale.ROOT)))
          result.put(key, "[REDACTED_PAYLOAD]");
        else result.put(key, cleanValue(entry.getValue(), depth + 1));
      }
      return result;
    }
    if (value instanceof Collection<?> collection)
      return collection.stream().limit(32).map(item -> cleanValue(item, depth + 1)).toList();
    return message(String.valueOf(value));
  }
}
