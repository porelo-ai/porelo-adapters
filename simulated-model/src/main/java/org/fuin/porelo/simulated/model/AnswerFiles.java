package org.fuin.porelo.simulated.model;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import org.fuin.porelo.simulated.model.Answers.Answer;
import org.fuin.porelo.simulated.model.Answers.Beside;
import org.fuin.porelo.simulated.model.Answers.Call;
import org.fuin.porelo.simulated.model.Answers.Content;
import org.fuin.porelo.simulated.model.Answers.Conversation;
import org.fuin.porelo.simulated.model.Answers.RefusedConversation;
import org.fuin.porelo.simulated.model.Answers.RefusedKey;
import org.fuin.porelo.simulated.model.Answers.Value;
import org.jspecify.annotations.Nullable;

/** Reads the files of answers and refuses what it does not know. */
final class AnswerFiles {

    private static final ObjectMapper YAML =
            YAMLMapper.builder()
                    .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .build();

    private final List<Conversation> conversations = new ArrayList<>();
    private final List<Beside> besides = new ArrayList<>();
    private final List<RefusedKey> refusedKeys = new ArrayList<>();
    private final List<RefusedConversation> refusedConversations = new ArrayList<>();
    private final Set<String> names = new HashSet<>();

    private AnswerFiles() {}

    static Answers read(final List<Path> files) throws UnusableInput {
        final AnswerFiles all = new AnswerFiles();
        for (final Path file : files) {
            all.add(file, parsed(file));
        }
        return new Answers(
                List.copyOf(all.conversations),
                List.copyOf(all.besides),
                List.copyOf(all.refusedKeys),
                List.copyOf(all.refusedConversations));
    }

    /**
     * Jackson's own message can quote the file, and the file can hold a key: only the place is
     * told.
     */
    private static RawFile parsed(final Path file) throws UnusableInput {
        final String content;
        try {
            content = Files.readString(file);
        } catch (final IOException unreadable) {
            throw new UnusableInput(
                    file + ": cannot be read (" + unreadable.getClass().getSimpleName() + ")");
        }
        final RawFile raw;
        try {
            raw = YAML.readValue(content, RawFile.class);
        } catch (final JsonProcessingException refused) {
            final JsonLocation place = refused.getLocation();
            throw new UnusableInput(
                    file
                            + (place == null
                                    ? ""
                                    : ", line "
                                            + place.getLineNr()
                                            + ", column "
                                            + place.getColumnNr())
                            + (refused instanceof UnrecognizedPropertyException
                                    ? ": a field the program does not know"
                                    : ": is not written as a file of answers"));
        }
        if (raw == null) {
            throw new UnusableInput(file + ": is empty");
        }
        return raw;
    }

    private void add(final Path file, final RawFile raw) throws UnusableInput {
        for (final RawConversation one : entries(file, "conversations", raw.conversations())) {
            final String name = newName(file, "conversations", one.name());
            final String where = file + ": the conversation \"" + name + "\"";
            conversations.add(
                    new Conversation(
                            name,
                            text(where, "first", one.first()),
                            answers(where, one.answers())));
        }
        for (final RawRequest one : entries(file, "requests", raw.requests())) {
            final String name = newName(file, "requests", one.name());
            besides.add(beside(file + ": the request \"" + name + "\"", name, one));
        }
        for (final RawRefusal one : entries(file, "refused", raw.refused())) {
            final String name = newName(file, "refused", one.name());
            final String where = file + ": the refusal \"" + name + "\"";
            if ((one.key() == null) == (one.first() == null)) {
                throw new UnusableInput(where + " needs either \"key\" or \"first\"");
            }
            if (one.key() != null) {
                if (refusedKeys.stream().anyMatch(other -> other.key().equals(one.key()))) {
                    throw new UnusableInput(where + " has the key of another refusal");
                }
                refusedKeys.add(new RefusedKey(name, text(where, "key", one.key())));
            } else {
                refusedConversations.add(
                        new RefusedConversation(name, text(where, "first", one.first())));
            }
        }
    }

    private static List<Answer> answers(final String where, final @Nullable List<RawAnswer> raw)
            throws UnusableInput {
        final List<Answer> answers = new ArrayList<>();
        final Set<String> own = new HashSet<>();
        for (final RawAnswer one : entries(where, "answers", raw)) {
            final String name = text(where + ", an answer", "name", one.name());
            final String here = where + ", the answer \"" + name + "\"";
            if (!own.add(name)) {
                throw new UnusableInput(here + " is named twice");
            }
            if (one.newest() == null) {
                throw new UnusableInput(here + " needs \"newest\"");
            }
            final Content content = content(here, one.text(), one.calls());
            answers.add(
                    new Answer(
                            name,
                            one.newest(),
                            values(here, one.values(), content),
                            content,
                            Boolean.TRUE.equals(one.repeat())));
        }
        if (answers.isEmpty()) {
            throw new UnusableInput(where + " needs \"answers\"");
        }
        return List.copyOf(answers);
    }

    private static List<Value> values(
            final String where, final @Nullable List<@Nullable RawValue> raw, final Content content)
            throws UnusableInput {
        final List<Value> values = new ArrayList<>();
        final Set<String> own = new HashSet<>();
        final Set<String> marked = Values.marked(content);
        for (final RawValue one : entries(where, "values", raw)) {
            final String name = text(where + ", a value", "name", one.name());
            final String here = where + ", the value \"" + name + "\"";
            if (!Values.isName(name)) {
                throw new UnusableInput(
                        here + " may have only letters, digits, \"-\" and \"_\" in its name");
            }
            if (!own.add(name)) {
                throw new UnusableInput(here + " is named twice");
            }
            if (!marked.contains(name)) {
                throw new UnusableInput(here + " has no place in the answer");
            }
            values.add(new Value(name, expression(here, text(here, "find", one.find()))));
        }
        return List.copyOf(values);
    }

    /** The reason of a refused expression quotes the file, so it is not told. */
    private static Pattern expression(final String where, final String find) throws UnusableInput {
        final Pattern expression;
        try {
            expression = Pattern.compile(find);
        } catch (final PatternSyntaxException refused) {
            throw new UnusableInput(where + " has a \"find\" that is no regular expression");
        }
        if (expression.matcher("").groupCount() != 1) {
            throw new UnusableInput(where + " needs exactly one group in \"find\"");
        }
        return expression;
    }

    private static Beside beside(final String where, final String name, final RawRequest raw)
            throws UnusableInput {
        final String method = text(where, "method", raw.method());
        final String path = text(where, "path", raw.path());
        final boolean messages = Request.isMessages(method, path);
        final boolean head = method.equals("HEAD");
        if (messages ? raw.json() != null : raw.text() != null || raw.calls() != null) {
            throw new UnusableInput(
                    where
                            + (messages
                                    ? " goes to the Messages API and cannot give \"json\""
                                    : " can give \"text\" or \"calls\" only to the Messages API"));
        }
        if (!messages && !head && raw.json() == null) {
            throw new UnusableInput(where + " needs \"json\"");
        }
        if (head && raw.json() != null) {
            throw new UnusableInput(where + " is a HEAD and cannot give \"json\"");
        }
        if (!messages && raw.holds() != null) {
            throw new UnusableInput(where + " can name \"holds\" only for the Messages API");
        }
        return new Beside(
                name,
                method,
                path,
                messages ? text(where, "holds", raw.holds()) : null,
                messages ? content(where, raw.text(), raw.calls()) : null,
                raw.json(),
                Boolean.TRUE.equals(raw.repeat()));
    }

    private static Content content(
            final String where, final @Nullable String text, final @Nullable List<RawCall> raw)
            throws UnusableInput {
        final List<Call> calls = new ArrayList<>();
        for (final RawCall one : entries(where, "calls", raw)) {
            final JsonNode input = one.input();
            if (input == null || !input.isObject()) {
                throw new UnusableInput(where + ", a call needs \"input\" with the tool's fields");
            }
            calls.add(new Call(text(where + ", a call", "tool", one.tool()), input));
        }
        if (calls.isEmpty() && (text == null || text.isEmpty())) {
            throw new UnusableInput(where + " needs \"text\" or \"calls\"");
        }
        return new Content(text == null || text.isEmpty() ? null : text, List.copyOf(calls));
    }

    private String newName(final Path file, final String list, final @Nullable String name)
            throws UnusableInput {
        final String given = text(file + ": an entry of \"" + list + "\"", "name", name);
        if (!names.add(given)) {
            throw new UnusableInput(file + ": the name \"" + given + "\" is used twice");
        }
        return given;
    }

    private static String text(final String where, final String field, final @Nullable String value)
            throws UnusableInput {
        if (value == null || value.isBlank()) {
            throw new UnusableInput(where + " needs \"" + field + "\"");
        }
        return value;
    }

    private static <T> List<T> entries(
            final Object where, final String list, final @Nullable List<@Nullable T> raw)
            throws UnusableInput {
        final List<T> entries = new ArrayList<>();
        if (raw != null) {
            for (final T one : raw) {
                if (one == null) {
                    throw new UnusableInput(where + ": an empty entry in \"" + list + "\"");
                }
                entries.add(one);
            }
        }
        return entries;
    }

    /** A file as it is written. */
    record RawFile(
            @Nullable List<@Nullable RawConversation> conversations,
            @Nullable List<@Nullable RawRequest> requests,
            @Nullable List<@Nullable RawRefusal> refused) {}

    /** A conversation as it is written. */
    record RawConversation(
            @Nullable String name,
            @Nullable String first,
            @Nullable List<@Nullable RawAnswer> answers) {}

    /** An answer as it is written. */
    record RawAnswer(
            @Nullable String name,
            @Nullable String newest,
            @Nullable List<@Nullable RawValue> values,
            @Nullable String text,
            @Nullable List<@Nullable RawCall> calls,
            @Nullable Boolean repeat) {}

    /** A value as it is written. */
    record RawValue(@Nullable String name, @Nullable String find) {}

    /** A call as it is written. */
    record RawCall(@Nullable String tool, @Nullable JsonNode input) {}

    /** A request beside the conversations as it is written. */
    record RawRequest(
            @Nullable String name,
            @Nullable String method,
            @Nullable String path,
            @Nullable String holds,
            @Nullable String text,
            @Nullable List<@Nullable RawCall> calls,
            @Nullable JsonNode json,
            @Nullable Boolean repeat) {}

    /** A refusal as it is written. */
    record RawRefusal(@Nullable String name, @Nullable String key, @Nullable String first) {}
}
