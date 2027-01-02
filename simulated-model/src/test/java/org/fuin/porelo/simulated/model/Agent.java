package org.fuin.porelo.simulated.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import javax.net.ssl.SSLContext;

/** Talks to the simulated model as an agent program does: it sends its whole conversation. */
final class Agent {

    static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient client;
    private final String address;
    private final String key;
    private final boolean stream;
    private final ArrayNode messages = JSON.createArrayNode();

    Agent(final SSLContext trusting, final String address, final String key, final boolean stream) {
        this.client = HttpClient.newBuilder().sslContext(trusting).build();
        this.address = address;
        this.key = key;
        this.stream = stream;
    }

    /** The person's words, after a part an agent program adds itself. */
    Agent says(final String text) {
        final ArrayNode parts = messages.addObject().put("role", "user").putArray("content");
        parts.addObject().put("type", "text").put("text", "<reminder>Be brief.</reminder>");
        parts.addObject().put("type", "text").put("text", text);
        return this;
    }

    /** The result of the newest answer's first call of a tool. */
    Agent returns(final String result) {
        String id = null;
        for (final JsonNode block : messages.get(messages.size() - 1).path("content")) {
            if (id == null && block.path("type").asText().equals("tool_use")) {
                id = block.path("id").asText();
            }
        }
        if (id == null || id.isEmpty()) {
            throw new IllegalStateException("The newest answer calls no tool: " + messages);
        }
        messages.addObject()
                .put("role", "user")
                .putArray("content")
                .addObject()
                .put("type", "tool_result")
                .put("tool_use_id", id)
                .putArray("content")
                .addObject()
                .put("type", "text")
                .put("text", result);
        return this;
    }

    /** Asks with all that was said, and keeps the content of an answer for the next request. */
    Reply asks() throws Exception {
        final ObjectNode body =
                JSON.createObjectNode().put("model", "a-model").put("stream", stream);
        body.putArray("system").addObject().put("type", "text").put("text", "You are an agent.");
        body.putArray("tools").addObject().put("name", "Bash");
        body.set("messages", messages);
        final Reply reply = sends("POST", "/v1/messages?beta=true", body.toString());
        if (reply.status() == 200) {
            messages.addObject()
                    .put("role", "assistant")
                    .set("content", reply.message().path("content"));
        }
        return reply;
    }

    Reply sends(final String method, final String path, final String body) throws Exception {
        final HttpResponse<String> response =
                client.send(
                        HttpRequest.newBuilder(URI.create(address + path))
                                .timeout(Duration.ofSeconds(20))
                                .header("x-api-key", key)
                                .header("x-marker", "a-header-of-the-agent")
                                .method(method, HttpRequest.BodyPublishers.ofString(body))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        return new Reply(
                response.statusCode(),
                response.headers().firstValue("content-type").orElse(""),
                response.body());
    }

    /** An answer as it arrived. */
    record Reply(int status, String type, String body) {

        /** The whole message, put together from its events when it was streamed. */
        JsonNode message() throws Exception {
            if (!type.equals("text/event-stream")) {
                return JSON.readTree(body);
            }
            final ObjectNode message = JSON.createObjectNode();
            final List<String> order = new ArrayList<>();
            StringBuilder said = new StringBuilder();
            for (final String event : body.split("\n\n")) {
                final String[] lines = event.split("\n");
                final JsonNode data = JSON.readTree(lines[1].substring("data: ".length()));
                final String name = data.path("type").asText();
                if (!lines[0].equals("event: " + name)) {
                    throw new IllegalStateException("The event's name is not its type: " + event);
                }
                order.add(name);
                if (data.has("index")
                        && data.get("index").asInt()
                                != message.path("content").size()
                                        - (name.equals("content_block_start") ? 0 : 1)) {
                    throw new IllegalStateException("The event names another block: " + event);
                }
                switch (name) {
                    case "message_start" -> message.setAll((ObjectNode) data.get("message"));
                    case "content_block_start" -> {
                        message.withArray("content").add(data.get("content_block"));
                        said = new StringBuilder();
                    }
                    case "content_block_delta" ->
                            said.append(data.at("/delta/text").asText())
                                    .append(data.at("/delta/partial_json").asText());
                    case "content_block_stop" -> {
                        final ObjectNode block =
                                (ObjectNode) message.get("content").get(data.get("index").asInt());
                        if (block.has("input")) {
                            block.set("input", JSON.readTree(said.toString()));
                        } else {
                            block.put("text", said.toString());
                        }
                    }
                    case "message_delta" -> {
                        message.setAll((ObjectNode) data.get("delta"));
                        message.set("usage", data.get("usage"));
                    }
                    default -> {
                        // The end carries nothing.
                    }
                }
            }
            if (!order.getLast().equals("message_stop")) {
                throw new IllegalStateException("The stream has no end: " + order);
            }
            return message;
        }

        String error() throws Exception {
            return JSON.readTree(body).at("/error/message").asText();
        }
    }
}
