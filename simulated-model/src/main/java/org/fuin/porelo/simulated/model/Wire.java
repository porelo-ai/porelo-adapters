package org.fuin.porelo.simulated.model;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.simulated.model.Answers.Call;
import org.fuin.porelo.simulated.model.Answers.Content;

/** Writes answers as Anthropic's Messages API does. */
final class Wire {

    private static final String JSON_TYPE = "application/json";

    private static final ObjectMapper JSON = new ObjectMapper();

    private Wire() {}

    /** An answer as it goes out. */
    record Reply(int status, String type, String body) {}

    static Reply json(final JsonNode body) {
        return new Reply(200, JSON_TYPE, written(body));
    }

    static Reply nothing() {
        return new Reply(200, JSON_TYPE, "");
    }

    static Reply error(final int status, final String type, final String message) {
        final ObjectNode body = JSON.createObjectNode().put("type", "error");
        body.putObject("error").put("type", type).put("message", message);
        return new Reply(status, JSON_TYPE, written(body));
    }

    /**
     * The model's answer; {@code place} keeps the ids of a conversation's tool calls apart. The
     * fields stand in the provider's order, since readers of a transcript rely on it.
     */
    static Reply content(final Request request, final Content content, final int place) {
        final List<ObjectNode> blocks = blocks(content, place);
        final String stop = content.calls().isEmpty() ? "end_turn" : "tool_use";
        final ObjectNode message =
                JSON.createObjectNode()
                        .put("model", request.model())
                        .put("id", "msg_" + place)
                        .put("type", "message")
                        .put("role", "assistant");
        final ArrayNode said = message.putArray("content");
        message.putNull("stop_reason").putNull("stop_sequence");
        message.set("usage", usage(request.wantsStream() ? 1 : 5));
        if (!request.wantsStream()) {
            blocks.forEach(said::add);
            message.put("stop_reason", stop);
            return json(message);
        }
        final StringBuilder events = new StringBuilder();
        final ObjectNode start = event("message_start");
        start.set("message", message);
        append(events, start);
        for (int index = 0; index < blocks.size(); index++) {
            appendBlock(events, index, blocks.get(index));
        }
        final ObjectNode end = event("message_delta");
        end.putObject("delta").put("stop_reason", stop).putNull("stop_sequence");
        end.set("usage", usage(5));
        append(events, end);
        append(events, event("message_stop"));
        return new Reply(200, "text/event-stream", events.toString());
    }

    private static List<ObjectNode> blocks(final Content content, final int place) {
        final List<ObjectNode> blocks = new ArrayList<>();
        final String text = content.text();
        if (text != null) {
            blocks.add(JSON.createObjectNode().put("type", "text").put("text", text));
        }
        for (final Call call : content.calls()) {
            final ObjectNode block =
                    JSON.createObjectNode()
                            .put("type", "tool_use")
                            .put("id", "toolu_" + place + "_" + (blocks.size() + 1))
                            .put("name", call.tool());
            block.set("input", call.input());
            blocks.add(block);
        }
        return blocks;
    }

    private static void appendBlock(
            final StringBuilder events, final int index, final ObjectNode block) {
        final ObjectNode empty = block.deepCopy();
        final ObjectNode delta = JSON.createObjectNode();
        if (block.has("text")) {
            empty.put("text", "");
            delta.put("type", "text_delta").put("text", block.path("text").asText());
        } else {
            empty.putObject("input");
            delta.put("type", "input_json_delta").put("partial_json", written(block.path("input")));
        }
        final ObjectNode start = event("content_block_start").put("index", index);
        start.set("content_block", empty);
        append(events, start);
        final ObjectNode said = event("content_block_delta").put("index", index);
        said.set("delta", delta);
        append(events, said);
        append(events, event("content_block_stop").put("index", index));
    }

    private static ObjectNode usage(final int out) {
        return JSON.createObjectNode()
                .put("input_tokens", 10)
                .put("cache_creation_input_tokens", 0)
                .put("cache_read_input_tokens", 0)
                .put("output_tokens", out);
    }

    private static ObjectNode event(final String type) {
        return JSON.createObjectNode().put("type", type);
    }

    private static void append(final StringBuilder events, final ObjectNode event) {
        events.append("event: ")
                .append(event.path("type").asText())
                .append("\ndata: ")
                .append(written(event))
                .append("\n\n");
    }

    /** The JSON in one line, since a line break would end an event's data. */
    static String written(final JsonNode node) {
        try {
            return JSON.writeValueAsString(node);
        } catch (final JsonProcessingException impossible) {
            throw new IllegalStateException("A tree of JSON could not be written", impossible);
        }
    }

    static ObjectNode object() {
        return JSON.createObjectNode();
    }
}
