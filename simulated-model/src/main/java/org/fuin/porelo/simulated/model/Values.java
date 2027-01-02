package org.fuin.porelo.simulated.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.simulated.model.Answers.Answer;
import org.fuin.porelo.simulated.model.Answers.Call;
import org.fuin.porelo.simulated.model.Answers.Content;
import org.fuin.porelo.simulated.model.Answers.Value;

/** Takes an answer's values from the newest message and puts them where the answer marks them. */
final class Values {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_-]+");

    private static final Pattern MARK = Pattern.compile("\\{\\{(" + NAME.pattern() + ")}}");

    private Values() {}

    static boolean isName(final String name) {
        return NAME.matcher(name).matches();
    }

    /** Every name a content marks. */
    static Set<String> marked(final Content content) {
        final Set<String> names = new HashSet<>();
        replaced(
                content,
                text -> {
                    MARK.matcher(text).results().forEach(mark -> names.add(mark.group(1)));
                    return text;
                });
        return names;
    }

    /** The answer's content with each of its values in place; any other mark stays as written. */
    static Content filled(final Answer answer, final String newest) throws NotFound {
        if (answer.values().isEmpty()) {
            return answer.content();
        }
        final Map<String, String> found = new HashMap<>();
        for (final Value value : answer.values()) {
            found.put(value.name(), found(answer, value, newest));
        }
        // In one pass, so that a mark inside a value is not taken for one of the answer's.
        return replaced(
                answer.content(),
                text ->
                        MARK.matcher(text)
                                .replaceAll(
                                        mark ->
                                                Matcher.quoteReplacement(
                                                        found.getOrDefault(
                                                                mark.group(1), mark.group()))));
    }

    private static String found(final Answer answer, final Value value, final String newest)
            throws NotFound {
        final Set<String> texts = new HashSet<>();
        final Matcher matcher = value.find().matcher(newest);
        try {
            while (matcher.find()) {
                final String text = matcher.group(1);
                if (text != null) {
                    texts.add(text);
                }
            }
        } catch (final StackOverflowError tooDeep) {
            // Java's expressions recurse; the request must still be told as one without an answer.
            throw new NotFound(
                    "the value \""
                            + value.name()
                            + "\" of the answer \""
                            + answer.name()
                            + "\" has an expression too deep for the newest message");
        }
        if (texts.size() != 1) {
            throw new NotFound(
                    "the value \""
                            + value.name()
                            + "\" of the answer \""
                            + answer.name()
                            + (texts.isEmpty()
                                    ? "\" is not in the newest message"
                                    : "\" is in the newest message with "
                                            + texts.size()
                                            + " different texts"));
        }
        return texts.iterator().next();
    }

    private static Content replaced(final Content content, final UnaryOperator<String> change) {
        final String text = content.text();
        final List<Call> calls =
                content.calls().stream()
                        .map(call -> new Call(call.tool(), replaced(call.input(), change)))
                        .toList();
        return new Content(text == null ? null : change.apply(text), calls);
    }

    private static JsonNode replaced(final JsonNode node, final UnaryOperator<String> change) {
        if (node.isTextual()) {
            return TextNode.valueOf(change.apply(node.textValue()));
        }
        if (node instanceof ObjectNode object) {
            final ObjectNode copy = object.objectNode();
            object.properties()
                    .forEach(field -> copy.set(field.getKey(), replaced(field.getValue(), change)));
            return copy;
        }
        if (node instanceof ArrayNode array) {
            final ArrayNode copy = array.arrayNode();
            array.forEach(one -> copy.add(replaced(one, change)));
            return copy;
        }
        return node;
    }

    /** That a value has no one text, and why; the texts are not told, since one can be a key. */
    static final class NotFound extends Exception {

        private static final long serialVersionUID = 1L;

        private final String reason;

        NotFound(final String reason) {
            super(reason);
            this.reason = reason;
        }

        String reason() {
            return reason;
        }
    }
}
