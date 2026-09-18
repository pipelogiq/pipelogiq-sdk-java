package io.pipelogiq.sdk.agent.model;

import com.fasterxml.jackson.core.*;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.*;
import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.util.*;

/**
 * Java action names are readable; persisted numeric actions remain compatible with .NET contexts.
 */
@JsonSerialize(using = Decision.Serializer.class)
@JsonDeserialize(using = Decision.Deserializer.class)
public record Decision(
    String action,
    ToolCall toolCall,
    List<ToolCall> mutationsToConfirm,
    String reasoning,
    String finalAnswer,
    String rawDecisionJson,
    Usage tokenUsage) {
  public Decision {
    mutationsToConfirm = mutationsToConfirm == null ? List.of() : List.copyOf(mutationsToConfirm);
  }

  public static Decision done(String text) {
    return new Decision("done", null, List.of(), null, text, null, null);
  }

  public static Decision call(ToolCall call) {
    return new Decision("call_tool", call, List.of(), null, null, null, null);
  }

  public static Decision confirm(List<ToolCall> calls) {
    return new Decision("need_confirmation", null, calls, null, null, null, null);
  }

  public static final class Serializer extends JsonSerializer<Decision> {
    @Override
    public void serialize(Decision d, JsonGenerator g, SerializerProvider p) throws IOException {
      g.writeStartObject();
      g.writeNumberField(
          "action",
          switch (d.action) {
            case "call_tool", "CallTool", "0" -> 0;
            case "need_confirmation", "NeedConfirmation", "1" -> 1;
            case "done", "Done", "2" -> 2;
            default -> throw new IllegalArgumentException("Invalid action: " + d.action);
          });
      g.writeObjectField("toolCall", d.toolCall);
      g.writeObjectField("mutationsToConfirm", d.mutationsToConfirm);
      g.writeObjectField("reasoning", d.reasoning);
      g.writeObjectField("finalAnswer", d.finalAnswer);
      g.writeObjectField("rawDecisionJson", d.rawDecisionJson);
      g.writeObjectField("tokenUsage", d.tokenUsage);
      g.writeEndObject();
    }
  }

  public static final class Deserializer extends JsonDeserializer<Decision> {
    @Override
    public Decision deserialize(JsonParser parser, DeserializationContext context)
        throws IOException {
      JsonNode n = parser.getCodec().readTree(parser);
      String action = get(n, "action").asText("2");
      action =
          switch (action) {
            case "0", "CallTool" -> "call_tool";
            case "1", "NeedConfirmation" -> "need_confirmation";
            case "2", "Done" -> "done";
            default -> action;
          };
      ToolCall tool =
          get(n, "toolCall").isNull() || get(n, "toolCall").isMissingNode()
              ? null
              : parser.getCodec().treeToValue(get(n, "toolCall"), ToolCall.class);
      var calls = new ArrayList<ToolCall>();
      for (JsonNode value : get(n, "mutationsToConfirm"))
        calls.add(parser.getCodec().treeToValue(value, ToolCall.class));
      Usage usage =
          get(n, "tokenUsage").isNull() || get(n, "tokenUsage").isMissingNode()
              ? null
              : parser.getCodec().treeToValue(get(n, "tokenUsage"), Usage.class);
      return new Decision(
          action,
          tool,
          calls,
          get(n, "reasoning").asText(null),
          get(n, "finalAnswer").asText(null),
          get(n, "rawDecisionJson").asText(null),
          usage);
    }

    private static JsonNode get(JsonNode n, String name) {
      for (var it = n.fields(); it.hasNext(); ) {
        var e = it.next();
        if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
      }
      return MissingNode.getInstance();
    }
  }
}
