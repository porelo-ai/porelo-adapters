package org.fuin.porelo.simulated.model;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** What all files of answers hold together, checked. */
record Answers(
        List<Conversation> conversations,
        List<Beside> besides,
        List<RefusedKey> refusedKeys,
        List<RefusedConversation> refusedConversations) {

    /** One call of a tool. */
    record Call(String tool, JsonNode input) {}

    /** What the model says: a text, calls of tools, or both. */
    record Content(@Nullable String text, List<Call> calls) {}

    /** A text known only during the run: the one group of an expression for the newest message. */
    record Value(String name, Pattern find) {}

    /** The answer for one place in a conversation. */
    record Answer(
            String name, String newest, List<Value> values, Content content, boolean repeat) {}

    /** A conversation, known by a text before its first answer. */
    record Conversation(String name, String first, List<Answer> answers) {}

    /**
     * The answer for a request beside the conversations: content for one to the Messages API, JSON
     * for another, neither for a HEAD.
     */
    record Beside(
            String name,
            String method,
            String path,
            @Nullable String holds,
            @Nullable Content content,
            @Nullable JsonNode json,
            boolean repeat) {}

    /** A key that is refused. */
    record RefusedKey(String name, String key) {

        /** Leaves the key out, so that no message can hold it. */
        @Override
        public String toString() {
            return "RefusedKey[" + name + "]";
        }
    }

    /** A conversation that is refused. */
    record RefusedConversation(String name, String first) {}
}
