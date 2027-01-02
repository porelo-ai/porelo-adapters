package org.fuin.porelo.simulated.model;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** One request of the agent program, with what the answers are chosen by. */
final class Request {

    private static final ObjectMapper JSON =
            new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private final String method;
    private final String path;
    private final @Nullable String key;
    private final JsonNode body;
    private final String opening;
    private final String newest;
    private final String everything;
    private final int answersHeld;

    Request(
            final String method,
            final String path,
            final @Nullable String key,
            final String content) {
        this.method = method;
        this.path = path;
        this.key = key;
        this.body = parsed(content);
        final List<String> before = new ArrayList<>();
        final List<String> after = new ArrayList<>();
        final List<String> all = new ArrayList<>();
        addText(body.path("system"), before);
        all.addAll(before);
        int held = 0;
        boolean answering = false;
        for (final JsonNode message : body.path("messages")) {
            final List<String> said = new ArrayList<>();
            addText(message.path("content"), said);
            all.addAll(said);
            final boolean assistant = message.path("role").asText().equals("assistant");
            if (assistant) {
                // One answer may come back as several messages in a row.
                held += answering ? 0 : 1;
                after.clear();
            } else {
                after.addAll(said);
                if (held == 0) {
                    before.addAll(said);
                }
            }
            answering = assistant;
        }
        this.opening = String.join("\n", before);
        this.newest = String.join("\n", after);
        this.everything = String.join("\n", all);
        this.answersHeld = held;
    }

    /** Whether this is the call the conversations run over. */
    static boolean isMessages(final String method, final String path) {
        return method.equals("POST") && path.equals("/v1/messages");
    }

    private static JsonNode parsed(final String content) {
        try {
            return JSON.readTree(content);
        } catch (final JsonProcessingException notJson) {
            return MissingNode.getInstance();
        }
    }

    /** Adds the texts of a content, which is a string or a list of parts, tool results included. */
    private static void addText(final JsonNode content, final List<String> texts) {
        if (content.isTextual()) {
            texts.add(content.textValue());
            return;
        }
        for (final JsonNode part : content) {
            switch (part.path("type").asText()) {
                case "text" -> texts.add(part.path("text").asText());
                case "tool_result" -> addText(part.path("content"), texts);
                default -> {
                    // A picture or a thought holds no text an answer is chosen by.
                }
            }
        }
    }

    String method() {
        return method;
    }

    String path() {
        return path;
    }

    @Nullable String key() {
        return key;
    }

    boolean toMessages() {
        return isMessages(method, path);
    }

    /** Whether the body is a JSON object. */
    boolean readable() {
        return body.isObject();
    }

    /** The system prompt and what was said before the first answer. */
    String opening() {
        return opening;
    }

    /** What was said after the last answer. */
    String newest() {
        return newest;
    }

    /** The system prompt and every message. */
    String everything() {
        return everything;
    }

    /** How many answers the conversation holds already. */
    int answersHeld() {
        return answersHeld;
    }

    boolean offersTools() {
        return !body.path("tools").isEmpty();
    }

    boolean wantsStream() {
        return body.path("stream").asBoolean();
    }

    String model() {
        return body.path("model").asText();
    }
}
