package org.fuin.porelo.issues.api;

import java.math.BigDecimal;
import java.net.URI;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Expectation;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.command.Position;
import org.fuin.porelo.issues.api.model.Author;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.Capability;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Comment;
import org.fuin.porelo.issues.api.model.CommentRef;
import org.fuin.porelo.issues.api.model.Field;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.LabelEdit;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.Schema;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.model.Version;
import org.fuin.porelo.issues.api.view.Related;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * Maps the Java types of {@code org.fuin.porelo.Issues1} to the maps the varlink wire carries and
 * back. Each sealed type is one struct with a {@code kind} and one optional member per case. A map
 * read from the wire is checked in full: an unknown {@code kind}, a missing or misshapen member, a
 * text beyond the contract's bounds and a value a type refuses are all the adapter's fault and
 * refused as {@link BuildReaderException}, never a {@code NullPointerException} and never a silent
 * default.
 */
final class IssuesWire {

    /** The longest a write may be given. */
    private static final Duration MOST_WITHIN = Duration.ofDays(1);

    private IssuesWire() {
        throw new UnsupportedOperationException("Utility class");
    }

    // ---------------------------------------------------------------- shape helpers

    /** The refusal of an answer or a parameter of the wrong shape. */
    private static BuildReaderException malformed(final String message) {
        return new BuildReaderException("malformed: " + message);
    }

    /**
     * Makes a value of a type that refuses what it cannot hold, turning the refusal into the
     * malformed-answer exception.
     */
    private static <T> T made(final String what, final Supplier<T> make) {
        try {
            return make.get();
        } catch (IllegalArgumentException | DateTimeException | ArithmeticException ex) {
            throw malformed(what + " holds a value its type refuses: " + ex.getMessage());
        }
    }

    /** Reads an object member, refusing any other shape. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> object(final @Nullable Object value, final String what) {
        if (!(value instanceof Map<?, ?> raw)) {
            throw malformed(what + " is no object");
        }
        for (final Object key : raw.keySet()) {
            if (!(key instanceof String)) {
                throw malformed(what + " has a key that is no text");
            }
        }
        return (Map<String, Object>) raw;
    }

    static Map<String, Object> member(final Map<String, Object> in, final String name) {
        return object(in.get(name), name);
    }

    private static @Nullable Map<String, Object> optionalMember(
            final Map<String, Object> in, final String name) {
        return in.get(name) == null ? null : object(in.get(name), name);
    }

    static String text(final Map<String, Object> in, final String name) {
        if (!(in.get(name) instanceof String text)) {
            throw malformed(name + " is no text or is missing");
        }
        return text;
    }

    static @Nullable String optionalText(final Map<String, Object> in, final String name) {
        final Object value = in.get(name);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String text)) {
            throw malformed(name + " is no text");
        }
        return text;
    }

    static boolean flag(final Map<String, Object> in, final String name) {
        if (!(in.get(name) instanceof Boolean flag)) {
            throw malformed(name + " is no boolean or is missing");
        }
        return flag.booleanValue();
    }

    static long whole(final Map<String, Object> in, final String name) {
        final Object value = in.get(name);
        if (value == null) {
            throw malformed(name + " is missing");
        }
        return VarlinkNumbers.whole(value)
                .orElseThrow(() -> malformed(name + " is no whole number"));
    }

    /**
     * Writes how long a write may take.
     *
     * @param within the time
     * @return its milliseconds, at least one
     */
    static long withinMillis(final Duration within) {
        return Math.max(1, within.toMillis());
    }

    /**
     * Reads how long a write may take.
     *
     * @param in the call's parameters
     * @return the time
     */
    static Duration within(final Map<String, Object> in) {
        final long millis = whole(in, "withinMillis");
        if (millis < 1 || millis > MOST_WITHIN.toMillis()) {
            throw malformed("withinMillis is not between 1 and " + MOST_WITHIN.toMillis());
        }
        return Duration.ofMillis(millis);
    }

    static @Nullable Long optionalWhole(final Map<String, Object> in, final String name) {
        return in.get(name) == null ? null : Long.valueOf(whole(in, name));
    }

    static List<Object> list(final Map<String, Object> in, final String name) {
        if (!(in.get(name) instanceof List<?> values)) {
            throw malformed(name + " is no list or is missing");
        }
        for (final Object each : values) {
            if (each == null) {
                throw malformed(name + " holds a null");
            }
        }
        return List.copyOf(values);
    }

    private static @Nullable List<Object> optionalList(
            final Map<String, Object> in, final String name) {
        return in.get(name) == null ? null : list(in, name);
    }

    static <T> List<T> each(
            final Map<String, Object> in, final String name, final Function<Object, T> read) {
        final List<T> out = new ArrayList<>();
        for (final Object value : list(in, name)) {
            out.add(read.apply(value));
        }
        return out;
    }

    static List<String> texts(final Map<String, Object> in, final String name) {
        return each(in, name, value -> string(value, name));
    }

    static String string(final Object value, final String what) {
        if (!(value instanceof String text)) {
            throw malformed(what + " holds something that is no text");
        }
        return text;
    }

    static <T> Map<String, T> eachEntry(
            final Map<String, Object> in, final String name, final Function<Object, T> read) {
        final Map<String, T> out = new LinkedHashMap<>();
        for (final Map.Entry<String, Object> entry : member(in, name).entrySet()) {
            if (entry.getValue() == null) {
                throw malformed(name + " holds a null");
            }
            out.put(entry.getKey(), read.apply(entry.getValue()));
        }
        return out;
    }

    static void put(
            final Map<String, Object> out, final String name, final @Nullable Object value) {
        if (value != null) {
            out.put(name, value);
        }
    }

    private static <T> List<Object> all(final List<T> values, final Function<T, Object> write) {
        final List<Object> out = new ArrayList<>();
        for (final T each : values) {
            out.add(write.apply(each));
        }
        return out;
    }

    private static <T> Map<String, Object> allEntries(
            final Map<String, T> values, final Function<T, Object> write) {
        final Map<String, Object> out = new TreeMap<>();
        for (final Map.Entry<String, T> each : values.entrySet()) {
            out.put(each.getKey(), write.apply(each.getValue()));
        }
        return out;
    }

    /** An enum constant's name on the wire: {@code NOT_PLANNED} is {@code notPlanned}. */
    static String wire(final Enum<?> constant) {
        final StringBuilder out = new StringBuilder();
        boolean upper = false;
        for (final char each : constant.name().toCharArray()) {
            if (each == '_') {
                upper = true;
            } else {
                out.append(upper ? each : Character.toLowerCase(each));
                upper = false;
            }
        }
        return out.toString();
    }

    private static <E extends Enum<E>> E constant(
            final Map<String, Object> in, final String name, final Class<E> type) {
        final String given = text(in, name);
        for (final E each : type.getEnumConstants()) {
            if (wire(each).equals(given)) {
                return each;
            }
        }
        throw malformed(name + " names no " + type.getSimpleName() + ": " + shown(given));
    }

    private static <E extends Enum<E>> @Nullable E optionalConstant(
            final Map<String, Object> in, final String name, final Class<E> type) {
        return in.get(name) == null ? null : constant(in, name, type);
    }

    /** A given text, shortened, for a message. */
    private static String shown(final String given) {
        return given.length() > 40 ? given.substring(0, 40) + "..." : given;
    }

    // ---------------------------------------------------------------- access and board

    /**
     * Writes an access.
     *
     * @param access the access
     * @return {@code Access (api, token)}
     */
    static Map<String, Object> access(final Access access) {
        final Map<String, Object> out = new LinkedHashMap<>();
        put(out, "api", access.api() == null ? null : access.api().toString());
        out.put("token", access.token());
        return out;
    }

    /**
     * Reads an access.
     *
     * @param value the {@code Access}
     * @return the access
     */
    static Access access(final @Nullable Object value) {
        final Map<String, Object> in = object(value, "access");
        final @Nullable String api = optionalText(in, "api");
        return made(
                "access",
                () -> new Access(api == null ? null : URI.create(api), text(in, "token")));
    }

    /**
     * Reads the board a call names.
     *
     * @param value the text
     * @return the board
     */
    static BoardRef board(final @Nullable Object value) {
        if (!(value instanceof String text)) {
            throw malformed("board is no text or is missing");
        }
        return made("board", () -> new BoardRef(text));
    }

    // ---------------------------------------------------------------- tokens and references

    /** A change token: plain text within the contract's bound. */
    static ChangeToken token(final String given) {
        if (!IssuesProtocol.isCursor(given)) {
            throw malformed("a change token is plain text of 1 to 256 characters");
        }
        return new ChangeToken(given);
    }

    private static IssueRef reference(final String given) {
        if (!IssuesProtocol.isReference(given)) {
            throw malformed("an issue reference is 1 to 64 letters, digits and -_./#:");
        }
        return new IssueRef(given);
    }

    /** Reads an issue reference as the contract takes it. */
    static IssueRef issueRef(final Object value) {
        return reference(string(value, "an issue reference"));
    }

    // ---------------------------------------------------------------- the model

    /**
     * Writes an author.
     *
     * @param author the author
     * @return {@code Author}
     */
    static Map<String, Object> author(final Author author) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", author.name());
        out.put("standing", wire(author.standing()));
        return out;
    }

    /**
     * Reads an author.
     *
     * @param value the {@code Author}
     * @return the author
     */
    static Author author(final Object value) {
        final Map<String, Object> in = object(value, "author");
        return new Author(text(in, "name"), constant(in, "standing", Author.Standing.class));
    }

    private static @Nullable Author optionalAuthor(final Map<String, Object> in) {
        return in.get("author") == null ? null : author(in.get("author"));
    }

    /**
     * Writes a field value.
     *
     * @param value the value
     * @return {@code FieldValue (kind, value)}
     */
    static Map<String, Object> fieldValue(final FieldValue value) {
        final Map<String, Object> out = new LinkedHashMap<>();
        switch (value) {
            case FieldValue.Text text -> {
                out.put("kind", "text");
                out.put("value", text.value());
            }
            case FieldValue.Number number -> {
                out.put("kind", "number");
                out.put("value", number.value().toPlainString());
            }
            case FieldValue.Option option -> {
                out.put("kind", "option");
                out.put("value", option.name());
            }
            case FieldValue.Date date -> {
                out.put("kind", "date");
                out.put("value", date.value().toString());
            }
            case FieldValue.Iteration iteration -> {
                out.put("kind", "iteration");
                out.put("value", iteration.title());
            }
        }
        return out;
    }

    /**
     * Reads a field value.
     *
     * @param value the {@code FieldValue}
     * @return the value
     */
    static FieldValue fieldValue(final Object value) {
        final Map<String, Object> in = object(value, "field value");
        final String kind = text(in, "kind");
        final String given = text(in, "value");
        return made(
                "field value",
                () ->
                        switch (kind) {
                            case "text" -> new FieldValue.Text(given);
                            case "number" -> new FieldValue.Number(new BigDecimal(given));
                            case "option" -> new FieldValue.Option(given);
                            case "date" -> new FieldValue.Date(LocalDate.parse(given));
                            case "iteration" -> new FieldValue.Iteration(given);
                            default ->
                                    throw new IllegalArgumentException(
                                            "a field value of the kind " + shown(kind));
                        });
    }

    /**
     * Writes an issue, refusing one beyond the contract's bounds.
     *
     * @param issue the issue
     * @return {@code Issue}
     * @throws IllegalArgumentException when its text is beyond 1 MiB or a reference it names is
     *     none
     */
    static Map<String, Object> issue(final Issue issue) {
        if (!IssuesProtocol.fits(issue.title(), issue.body())) {
            throw new IllegalArgumentException("an issue beyond 1 MiB");
        }
        if (!IssuesProtocol.isReference(issue.ref().value())
                || issue.parent() != null && !IssuesProtocol.isReference(issue.parent().value())
                || !issue.children().stream()
                        .allMatch(each -> IssuesProtocol.isReference(each.value()))
                || !issue.blockedBy().stream()
                        .allMatch(each -> IssuesProtocol.isReference(each.value()))) {
            throw new IllegalArgumentException("an issue naming no reference");
        }
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("ref", issue.ref().value());
        put(out, "number", issue.number());
        out.put("url", issue.url().toString());
        out.put("scope", issue.scope().value());
        out.put("version", issue.version().value());
        out.put("updated", issue.updated().toString());
        put(out, "created", issue.created() == null ? null : issue.created().toString());
        put(out, "author", issue.author() == null ? null : author(issue.author()));
        out.put("title", issue.title());
        out.put("body", issue.body());
        put(out, "type", issue.type());
        out.put("open", issue.open());
        put(out, "closed", issue.closed() == null ? null : issue.closed().toString());
        put(out, "closeReason", issue.closeReason() == null ? null : wire(issue.closeReason()));
        out.put("assignees", issue.assignees());
        out.put("labels", issue.labels());
        put(out, "parent", issue.parent() == null ? null : issue.parent().value());
        out.put("children", all(issue.children(), IssueRef::value));
        out.put("blockedBy", all(issue.blockedBy(), IssueRef::value));
        out.put("onBoard", issue.onBoard());
        out.put("archived", issue.archived());
        put(out, "column", issue.column());
        out.put("movesTo", issue.movesTo());
        final Map<String, FieldValue> fields = new TreeMap<>();
        issue.fields().forEach((name, value) -> fields.put(name.value(), value));
        out.put("fields", allEntries(fields, IssuesWire::fieldValue));
        final Map<String, Instant> set = new TreeMap<>();
        issue.fieldsSet().forEach((name, time) -> set.put(name.value(), time));
        out.put("fieldsSet", allEntries(set, Instant::toString));
        return out;
    }

    /**
     * Reads an issue, refusing one beyond the contract's bounds.
     *
     * @param value the {@code Issue}
     * @return the issue
     */
    static Issue issue(final Object value) {
        final Map<String, Object> in = object(value, "issue");
        final String title = text(in, "title");
        final String body = text(in, "body");
        if (!IssuesProtocol.fits(title, body)) {
            throw malformed("an issue beyond 1 MiB");
        }
        final @Nullable String parent = optionalText(in, "parent");
        final Map<FieldName, FieldValue> fields = new LinkedHashMap<>();
        eachEntry(in, "fields", IssuesWire::fieldValue)
                .forEach((name, each) -> fields.put(fieldName(name), each));
        final Map<FieldName, Instant> fieldsSet = new LinkedHashMap<>();
        eachEntry(in, "fieldsSet", each -> instant(string(each, "fieldsSet")))
                .forEach((name, each) -> fieldsSet.put(fieldName(name), each));
        final @Nullable String created = optionalText(in, "created");
        final @Nullable String closed = optionalText(in, "closed");
        final String url = text(in, "url");
        return made(
                "issue",
                () ->
                        new Issue(
                                reference(text(in, "ref")),
                                optionalWhole(in, "number"),
                                URI.create(url),
                                new ScopeRef(text(in, "scope")),
                                new Version(text(in, "version")),
                                instant(text(in, "updated")),
                                created == null ? null : instant(created),
                                optionalAuthor(in),
                                title,
                                body,
                                optionalText(in, "type"),
                                flag(in, "open"),
                                closed == null ? null : instant(closed),
                                optionalConstant(in, "closeReason", CloseReason.class),
                                texts(in, "assignees"),
                                texts(in, "labels"),
                                parent == null ? null : reference(parent),
                                references(in, "children"),
                                references(in, "blockedBy"),
                                flag(in, "onBoard"),
                                flag(in, "archived"),
                                optionalText(in, "column"),
                                texts(in, "movesTo"),
                                fields,
                                fieldsSet));
    }

    private static FieldName fieldName(final String given) {
        return made("a field name", () -> new FieldName(given));
    }

    private static Instant instant(final String given) {
        return Instant.parse(given);
    }

    /**
     * Writes a schema.
     *
     * @param schema the schema
     * @return {@code Schema}
     */
    static Map<String, Object> schema(final Schema schema) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("columns", schema.columns());
        out.put("fields", all(schema.fields(), IssuesWire::field));
        out.put("types", schema.types());
        out.put("scopes", all(schema.scopes(), ScopeRef::value));
        final List<Object> capabilities = new ArrayList<>();
        // In the enum's order; an empty set that is no EnumSet cannot be copied into one.
        final EnumSet<Capability> offered = EnumSet.noneOf(Capability.class);
        offered.addAll(schema.capabilities());
        for (final Capability each : offered) {
            capabilities.add(wire(each));
        }
        out.put("capabilities", capabilities);
        final Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("title", Long.valueOf(schema.limits().title()));
        limits.put("body", Long.valueOf(schema.limits().body()));
        limits.put("comment", Long.valueOf(schema.limits().comment()));
        out.put("limits", limits);
        return out;
    }

    /**
     * Reads a schema.
     *
     * @param value the {@code Schema}
     * @return the schema
     */
    static Schema schema(final Object value) {
        final Map<String, Object> in = object(value, "schema");
        final Set<Capability> capabilities = EnumSet.noneOf(Capability.class);
        for (final Object each : list(in, "capabilities")) {
            capabilities.add(capability(string(each, "capabilities")));
        }
        final Map<String, Object> limits = member(in, "limits");
        return made(
                "schema",
                () ->
                        new Schema(
                                texts(in, "columns"),
                                each(in, "fields", IssuesWire::field),
                                texts(in, "types"),
                                each(in, "scopes", scope -> new ScopeRef(string(scope, "scopes"))),
                                capabilities,
                                new Schema.Limits(
                                        Math.toIntExact(whole(limits, "title")),
                                        Math.toIntExact(whole(limits, "body")),
                                        Math.toIntExact(whole(limits, "comment")))));
    }

    private static Capability capability(final String given) {
        for (final Capability each : Capability.values()) {
            if (wire(each).equals(given)) {
                return each;
            }
        }
        throw malformed("a capability named " + shown(given));
    }

    private static Map<String, Object> field(final Field field) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", field.name().value());
        out.put("kind", wire(field.kind()));
        out.put("options", field.options());
        return out;
    }

    private static Field field(final Object value) {
        final Map<String, Object> in = object(value, "field");
        return made(
                "field",
                () ->
                        new Field(
                                new FieldName(text(in, "name")),
                                constant(in, "kind", Field.Kind.class),
                                texts(in, "options")));
    }

    /**
     * Writes a comment.
     *
     * @param comment the comment
     * @return {@code Comment}
     */
    static Map<String, Object> comment(final Comment comment) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("ref", comment.ref().value());
        put(out, "url", comment.url() == null ? null : comment.url().toString());
        put(out, "author", comment.author() == null ? null : author(comment.author()));
        out.put("written", comment.written().toString());
        out.put("text", comment.text());
        return out;
    }

    /**
     * Reads a comment.
     *
     * @param value the {@code Comment}
     * @return the comment
     */
    static Comment comment(final Object value) {
        final Map<String, Object> in = object(value, "comment");
        final @Nullable String url = optionalText(in, "url");
        return made(
                "comment",
                () ->
                        new Comment(
                                new CommentRef(text(in, "ref")),
                                url == null ? null : URI.create(url),
                                optionalAuthor(in),
                                instant(text(in, "written")),
                                text(in, "text")));
    }

    /**
     * Writes a label.
     *
     * @param label the label
     * @return {@code Label}
     */
    static Map<String, Object> label(final Label label) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", label.name());
        put(out, "color", label.color());
        put(out, "description", label.description());
        return out;
    }

    /**
     * Reads a label.
     *
     * @param value the {@code Label}
     * @return the label
     */
    static Label label(final Object value) {
        final Map<String, Object> in = object(value, "label");
        return new Label(
                text(in, "name"), optionalText(in, "color"), optionalText(in, "description"));
    }

    /**
     * Writes a part.
     *
     * @param part the part
     * @return {@code Part (kind, field)}
     */
    static Map<String, Object> part(final Part part) {
        final Map<String, Object> out = new LinkedHashMap<>();
        switch (part) {
            case Part.Own own -> out.put("kind", wire(own));
            case Part.BoardField board -> {
                out.put("kind", "boardField");
                out.put("field", board.name().value());
            }
        }
        return out;
    }

    /**
     * Reads a part.
     *
     * @param value the {@code Part}
     * @return the part
     */
    static Part part(final Object value) {
        final Map<String, Object> in = object(value, "part");
        final String kind = text(in, "kind");
        final @Nullable String field = optionalText(in, "field");
        if ("boardField".equals(kind)) {
            if (field == null) {
                throw malformed("a boardField part names no field");
            }
            return new Part.BoardField(fieldName(field));
        }
        for (final Part.Own each : Part.Own.values()) {
            if (wire(each).equals(kind)) {
                if (field != null) {
                    throw malformed("a part that is no boardField names a field");
                }
                return each;
            }
        }
        throw malformed("a part of the kind " + shown(kind));
    }

    private static @Nullable Part optionalPart(final Map<String, Object> in, final String name) {
        return in.get(name) == null ? null : part(in.get(name));
    }

    // ---------------------------------------------------------------- failures

    /**
     * Writes a failure.
     *
     * @param failure the failure
     * @return {@code Failure}
     */
    static Map<String, Object> failure(final Failure failure) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("kind", kind(failure));
        out.put("message", failure.message());
        switch (failure) {
            case Failure.RateLimited limited ->
                    out.put("retryAfter", Long.valueOf(seconds(limited.retryAfter())));
            case Failure.NotFound missing -> out.put("what", missing.what());
            case Failure.NotSupported unsupported ->
                    out.put("capability", wire(unsupported.capability()));
            case Failure.Invalid invalid -> {
                put(out, "part", invalid.part() == null ? null : part(invalid.part()));
            }
            case Failure.Refused refused -> {
                put(out, "part", refused.part() == null ? null : part(refused.part()));
            }
            case Failure.CredentialRefused refused -> {}
            case Failure.Unreachable unreachable -> {}
            case Failure.NotLoaded notLoaded -> {}
            case Failure.Internal internal -> {}
        }
        return out;
    }

    /** A wait in whole seconds, rounded up so that nobody asks again too early. */
    private static long seconds(final Duration wait) {
        final long whole = Math.max(0, wait.getSeconds());
        return wait.isNegative() ? 0 : whole + (wait.getNano() > 0 ? 1 : 0);
    }

    private static String kind(final Failure failure) {
        return switch (failure) {
            case Failure.RateLimited limited -> "rateLimited";
            case Failure.CredentialRefused refused -> "credentialRefused";
            case Failure.NotFound missing -> "notFound";
            case Failure.NotSupported unsupported -> "notSupported";
            case Failure.Invalid invalid -> "invalid";
            case Failure.Refused refused -> "refused";
            case Failure.Unreachable unreachable -> "unreachable";
            case Failure.NotLoaded notLoaded -> "notLoaded";
            case Failure.Internal internal -> "internal";
        };
    }

    /**
     * Reads a failure.
     *
     * @param value the {@code Failure}
     * @return the failure
     */
    static Failure failure(final Object value) {
        final Map<String, Object> in = object(value, "failure");
        final String kind = text(in, "kind");
        final String message = text(in, "message");
        return made(
                "failure",
                () ->
                        switch (kind) {
                            case "rateLimited" ->
                                    new Failure.RateLimited(
                                            Duration.ofSeconds(nonNegative(in, "retryAfter")),
                                            message);
                            case "credentialRefused" -> new Failure.CredentialRefused(message);
                            case "notFound" -> new Failure.NotFound(text(in, "what"), message);
                            case "notSupported" ->
                                    new Failure.NotSupported(
                                            capability(text(in, "capability")), message);
                            case "invalid" ->
                                    new Failure.Invalid(optionalPart(in, "part"), message);
                            case "refused" ->
                                    new Failure.Refused(optionalPart(in, "part"), message);
                            case "unreachable" -> new Failure.Unreachable(message);
                            case "notLoaded" -> new Failure.NotLoaded(message);
                            case "internal" -> new Failure.Internal(message);
                            default -> throw malformed("a failure of the kind " + shown(kind));
                        });
    }

    private static long nonNegative(final Map<String, Object> in, final String name) {
        final long seconds = whole(in, name);
        if (seconds < 0) {
            throw malformed(name + " is negative");
        }
        return seconds;
    }

    /**
     * Names the varlink error a failure of a read is answered as.
     *
     * @param failure the failure
     * @return the error's short name, as the interface description declares it
     */
    static String errorName(final Failure failure) {
        final String kind = kind(failure);
        return Character.toUpperCase(kind.charAt(0)) + kind.substring(1);
    }

    /**
     * Returns the parameters of the error a failure of a read is answered as.
     *
     * @param failure the failure
     * @return the failure's members but its kind, which the error's name carries
     */
    static Map<String, Object> errorParameters(final Failure failure) {
        final Map<String, Object> parameters = failure(failure);
        parameters.remove("kind");
        return parameters;
    }

    /**
     * Reads a failure from the error a call was answered with.
     *
     * @param errorName the error's short name
     * @param parameters the error's parameters
     * @return the failure, or {@code null} when the error is none of the interface's failures
     */
    static @Nullable Failure failure(final String errorName, final Map<String, Object> parameters) {
        if (errorName.isEmpty()) {
            return null;
        }
        final String kind = Character.toLowerCase(errorName.charAt(0)) + errorName.substring(1);
        final Set<String> kinds =
                Set.of(
                        "rateLimited",
                        "credentialRefused",
                        "notFound",
                        "notSupported",
                        "invalid",
                        "refused",
                        "unreachable",
                        "notLoaded",
                        "internal");
        if (!kinds.contains(kind)) {
            return null;
        }
        final Map<String, Object> struct = new LinkedHashMap<>(parameters);
        struct.put("kind", kind);
        return failure(struct);
    }

    // ---------------------------------------------------------------- commands

    /**
     * Writes an issue a command names.
     *
     * @param id the issue
     * @return {@code IssueId (ref, local)}
     */
    static Map<String, Object> issueId(final IssueId id) {
        return switch (id) {
            case IssueRef ref -> Map.of("ref", ref.value());
            case LocalId local -> Map.of("local", local.value());
        };
    }

    /**
     * Reads an issue a command names.
     *
     * @param value the {@code IssueId}
     * @return the issue
     */
    static IssueId issueId(final Object value) {
        final Map<String, Object> in = object(value, "issue id");
        final @Nullable String ref = optionalText(in, "ref");
        final @Nullable String local = optionalText(in, "local");
        if (ref != null && local == null) {
            return reference(ref);
        }
        if (local != null && ref == null) {
            return made("a local id", () -> new LocalId(local));
        }
        throw malformed("an issue id sets exactly one of ref and local");
    }

    private static IssueId requiredIssueId(final Map<String, Object> in, final String name) {
        if (in.get(name) == null) {
            throw malformed(name + " is missing");
        }
        return issueId(in.get(name));
    }

    private static <T> Map<String, Object> members(
            final Members<T> members, final Function<T, Object> write) {
        final Map<String, Object> out = new LinkedHashMap<>();
        switch (members) {
            case Members.Exactly<T> exactly -> out.put("exactly", all(exactly.all(), write));
            case Members.Changed<T> changed -> {
                out.put("added", all(changed.added(), write));
                out.put("removed", all(changed.removed(), write));
            }
        }
        return out;
    }

    private static <T> Members<T> members(
            final Object value, final Function<Object, T> read, final String what) {
        final Map<String, Object> in = object(value, what);
        final @Nullable List<Object> exactly = optionalList(in, "exactly");
        final @Nullable List<Object> added = optionalList(in, "added");
        final @Nullable List<Object> removed = optionalList(in, "removed");
        if (exactly != null && added == null && removed == null) {
            return new Members.Exactly<>(convert(exactly, read));
        }
        if (exactly == null && added != null && removed != null) {
            return new Members.Changed<>(convert(added, read), convert(removed, read));
        }
        throw malformed(what + " sets exactly, or added and removed, and nothing else");
    }

    private static <T> List<T> convert(final List<Object> values, final Function<Object, T> read) {
        final List<T> out = new ArrayList<>();
        for (final Object each : values) {
            out.add(read.apply(each));
        }
        return out;
    }

    private static Map<String, Object> position(final Position position) {
        final Map<String, Object> out = new LinkedHashMap<>();
        switch (position) {
            case Position.First first -> out.put("kind", "first");
            case Position.Last last -> out.put("kind", "last");
            case Position.Before before -> {
                out.put("kind", "before");
                out.put("issue", issueId(before.issue()));
            }
            case Position.After after -> {
                out.put("kind", "after");
                out.put("issue", issueId(after.issue()));
            }
        }
        return out;
    }

    private static Position position(final Object value) {
        final Map<String, Object> in = object(value, "position");
        final String kind = text(in, "kind");
        return switch (kind) {
            case "first" -> new Position.First();
            case "last" -> new Position.Last();
            case "before" -> new Position.Before(requiredIssueId(in, "issue"));
            case "after" -> new Position.After(requiredIssueId(in, "issue"));
            default -> throw malformed("a position of the kind " + shown(kind));
        };
    }

    private static Map<String, Object> labelEdit(final LabelEdit edit) {
        final Map<String, Object> out = new LinkedHashMap<>();
        put(out, "name", edit.name());
        put(out, "color", edit.color());
        put(out, "description", edit.description());
        return out;
    }

    private static LabelEdit labelEdit(final Object value) {
        final Map<String, Object> in = object(value, "edit");
        return new LabelEdit(
                optionalText(in, "name"),
                optionalText(in, "color"),
                optionalText(in, "description"));
    }

    private static Map<String, Object> onIssue(
            final Command command, final IssueId issue, final String kind) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", command.id().value());
        out.put("kind", kind);
        out.put("issue", issueId(issue));
        return out;
    }

    private static Map<String, Object> onScope(
            final Command command, final ScopeRef scope, final String kind) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", command.id().value());
        out.put("kind", kind);
        out.put("scope", scope.value());
        return out;
    }

    /**
     * Writes a command.
     *
     * @param command the command
     * @return {@code Command}
     */
    static Map<String, Object> command(final Command command) {
        switch (command) {
            case Command.CreateIssue create -> {
                final Map<String, Object> out = onIssue(create, create.as(), "createIssue");
                out.put("scope", create.scope().value());
                out.put("text", create.title());
                out.put("body", create.body());
                put(out, "type", create.type());
                return out;
            }
            case Command.SetTitle set -> {
                final Map<String, Object> out = onIssue(set, set.issue(), "setTitle");
                out.put("text", set.title());
                return out;
            }
            case Command.SetBody set -> {
                final Map<String, Object> out = onIssue(set, set.issue(), "setBody");
                out.put("text", set.body());
                return out;
            }
            case Command.SetType set -> {
                final Map<String, Object> out = onIssue(set, set.issue(), "setType");
                out.put("type", set.type());
                return out;
            }
            case Command.Close close -> {
                final Map<String, Object> out = onIssue(close, close.issue(), "close");
                out.put("reason", wire(close.reason()));
                return out;
            }
            case Command.Reopen reopen -> {
                return onIssue(reopen, reopen.issue(), "reopen");
            }
            case Command.SetAssignees set -> {
                final Map<String, Object> out = onIssue(set, set.issue(), "setAssignees");
                out.put("members", members(set.assignees(), each -> each));
                return out;
            }
            case Command.SetLabels set -> {
                final Map<String, Object> out = onIssue(set, set.issue(), "setLabels");
                out.put("members", members(set.labels(), each -> each));
                return out;
            }
            case Command.SetParent set -> {
                final Map<String, Object> out = onIssue(set, set.issue(), "setParent");
                put(out, "parent", set.parent() == null ? null : issueId(set.parent()));
                return out;
            }
            case Command.SetChildren set -> {
                final Map<String, Object> out = onIssue(set, set.issue(), "setChildren");
                out.put("issues", members(set.children(), IssuesWire::issueId));
                return out;
            }
            case Command.SetBlockers set -> {
                final Map<String, Object> out = onIssue(set, set.issue(), "setBlockers");
                out.put("issues", members(set.blockedBy(), IssuesWire::issueId));
                return out;
            }
            case Command.PutOnBoard put -> {
                return onIssue(put, put.issue(), "putOnBoard");
            }
            case Command.MoveTo move -> {
                final Map<String, Object> out = onIssue(move, move.issue(), "moveTo");
                out.put("column", move.column());
                return out;
            }
            case Command.Rank rank -> {
                final Map<String, Object> out = onIssue(rank, rank.issue(), "rank");
                out.put("position", position(rank.position()));
                return out;
            }
            case Command.SetField set -> {
                final Map<String, Object> out = onIssue(set, set.issue(), "setField");
                out.put("field", set.field().value());
                put(out, "value", set.value() == null ? null : fieldValue(set.value()));
                return out;
            }
            case Command.AddComment add -> {
                final Map<String, Object> out = onIssue(add, add.issue(), "addComment");
                out.put("text", add.text());
                return out;
            }
            case Command.CreateLabel create -> {
                final Map<String, Object> out = onScope(create, create.scope(), "createLabel");
                out.put("label", label(create.label()));
                return out;
            }
            case Command.UpdateLabel update -> {
                final Map<String, Object> out = onScope(update, update.scope(), "updateLabel");
                out.put("name", update.name());
                out.put("edit", labelEdit(update.edit()));
                return out;
            }
            case Command.DeleteLabel delete -> {
                final Map<String, Object> out = onScope(delete, delete.scope(), "deleteLabel");
                out.put("name", delete.name());
                return out;
            }
        }
    }

    /**
     * Reads a command.
     *
     * @param value the {@code Command}
     * @return the command
     */
    static Command command(final Object value) {
        final Map<String, Object> in = object(value, "command");
        final CommandId id = made("a command id", () -> new CommandId(text(in, "id")));
        final String kind = text(in, "kind");
        return made("a " + shown(kind) + " command", () -> command(in, id, kind));
    }

    private static Command command(
            final Map<String, Object> in, final CommandId id, final String kind) {
        return switch (kind) {
            case "createIssue" -> {
                if (!(requiredIssueId(in, "issue") instanceof LocalId as)) {
                    throw malformed("a createIssue names its local id as issue.local");
                }
                yield new Command.CreateIssue(
                        id,
                        as,
                        new ScopeRef(text(in, "scope")),
                        text(in, "text"),
                        text(in, "body"),
                        optionalText(in, "type"));
            }
            case "setTitle" ->
                    new Command.SetTitle(id, requiredIssueId(in, "issue"), text(in, "text"));
            case "setBody" ->
                    new Command.SetBody(id, requiredIssueId(in, "issue"), text(in, "text"));
            case "setType" ->
                    new Command.SetType(id, requiredIssueId(in, "issue"), text(in, "type"));
            case "close" ->
                    new Command.Close(
                            id,
                            requiredIssueId(in, "issue"),
                            constant(in, "reason", CloseReason.class));
            case "reopen" -> new Command.Reopen(id, requiredIssueId(in, "issue"));
            case "setAssignees" ->
                    new Command.SetAssignees(
                            id,
                            requiredIssueId(in, "issue"),
                            members(
                                    required(in, "members"),
                                    each -> string(each, "members"),
                                    "members"));
            case "setLabels" ->
                    new Command.SetLabels(
                            id,
                            requiredIssueId(in, "issue"),
                            members(
                                    required(in, "members"),
                                    each -> string(each, "members"),
                                    "members"));
            case "setParent" ->
                    new Command.SetParent(
                            id,
                            requiredIssueId(in, "issue"),
                            in.get("parent") == null ? null : issueId(in.get("parent")));
            case "setChildren" ->
                    new Command.SetChildren(
                            id,
                            requiredIssueId(in, "issue"),
                            members(required(in, "issues"), IssuesWire::issueId, "issues"));
            case "setBlockers" ->
                    new Command.SetBlockers(
                            id,
                            requiredIssueId(in, "issue"),
                            members(required(in, "issues"), IssuesWire::issueId, "issues"));
            case "putOnBoard" -> new Command.PutOnBoard(id, requiredIssueId(in, "issue"));
            case "moveTo" ->
                    new Command.MoveTo(id, requiredIssueId(in, "issue"), text(in, "column"));
            case "rank" ->
                    new Command.Rank(
                            id, requiredIssueId(in, "issue"), position(required(in, "position")));
            case "setField" ->
                    new Command.SetField(
                            id,
                            requiredIssueId(in, "issue"),
                            fieldName(text(in, "field")),
                            in.get("value") == null ? null : fieldValue(in.get("value")));
            case "addComment" ->
                    new Command.AddComment(id, requiredIssueId(in, "issue"), text(in, "text"));
            case "createLabel" ->
                    new Command.CreateLabel(
                            id, new ScopeRef(text(in, "scope")), label(required(in, "label")));
            case "updateLabel" ->
                    new Command.UpdateLabel(
                            id,
                            new ScopeRef(text(in, "scope")),
                            text(in, "name"),
                            labelEdit(required(in, "edit")));
            case "deleteLabel" ->
                    new Command.DeleteLabel(id, new ScopeRef(text(in, "scope")), text(in, "name"));
            default -> throw malformed("a command of the kind " + shown(kind));
        };
    }

    private static Object required(final Map<String, Object> in, final String name) {
        final Object value = in.get(name);
        if (value == null) {
            throw malformed(name + " is missing");
        }
        return value;
    }

    /**
     * Writes a batch.
     *
     * @param batch the batch
     * @return {@code Batch}
     */
    static Map<String, Object> batch(final Batch batch) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", batch.id().value());
        out.put("expectations", all(batch.expectations(), IssuesWire::expectation));
        out.put("commands", all(batch.commands(), IssuesWire::command));
        return out;
    }

    /**
     * Reads a batch.
     *
     * @param value the {@code Batch}
     * @return the batch
     */
    static Batch batch(final Object value) {
        final Map<String, Object> in = object(value, "batch");
        return made(
                "batch",
                () ->
                        new Batch(
                                new BatchId(text(in, "id")),
                                each(in, "expectations", IssuesWire::expectation),
                                each(in, "commands", IssuesWire::command)));
    }

    private static Map<String, Object> expectation(final Expectation expectation) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("issue", expectation.issue().value());
        out.put("seen", expectation.seen().value());
        out.put("parts", all(sorted(expectation.parts()), IssuesWire::part));
        return out;
    }

    private static Expectation expectation(final Object value) {
        final Map<String, Object> in = object(value, "expectation");
        return made(
                "expectation",
                () ->
                        new Expectation(
                                reference(text(in, "issue")),
                                new Version(text(in, "seen")),
                                Set.copyOf(each(in, "parts", IssuesWire::part))));
    }

    /** A set of parts in a fixed order, so that the same set is the same bytes. */
    private static List<Part> sorted(final Set<Part> parts) {
        return parts.stream()
                .sorted(java.util.Comparator.comparing(part -> part(part).toString()))
                .toList();
    }

    // ---------------------------------------------------------------- results

    /**
     * Writes a command's result.
     *
     * @param result the result
     * @return {@code CommandResult}
     */
    static Map<String, Object> commandResult(final CommandResult result) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("command", result.command().value());
        switch (result) {
            case CommandResult.Done done -> out.put("kind", "done");
            case CommandResult.Unchanged unchanged -> out.put("kind", "unchanged");
            case CommandResult.Partly partly -> {
                out.put("kind", "partly");
                out.put("why", failure(partly.why()));
            }
            case CommandResult.Failed failed -> {
                out.put("kind", "failed");
                out.put("why", failure(failed.why()));
            }
            case CommandResult.Unknown unknown -> {
                out.put("kind", "unknown");
                out.put("why", failure(unknown.why()));
                out.put("lookedUp", unknown.lookedUp());
                out.put("matches", unknown.matches());
            }
            case CommandResult.NotSent notSent -> out.put("kind", "notSent");
        }
        return out;
    }

    /**
     * Reads a command's result.
     *
     * @param value the {@code CommandResult}
     * @return the result
     */
    static CommandResult commandResult(final Object value) {
        final Map<String, Object> in = object(value, "command result");
        final CommandId command = made("a command id", () -> new CommandId(text(in, "command")));
        final String kind = text(in, "kind");
        return switch (kind) {
            case "done" -> new CommandResult.Done(command);
            case "unchanged" -> new CommandResult.Unchanged(command);
            case "partly" -> new CommandResult.Partly(command, failure(required(in, "why")));
            case "failed" -> new CommandResult.Failed(command, failure(required(in, "why")));
            case "unknown" ->
                    new CommandResult.Unknown(
                            command,
                            failure(required(in, "why")),
                            flag(in, "lookedUp"),
                            texts(in, "matches"));
            case "notSent" -> new CommandResult.NotSent(command);
            default -> throw malformed("a command result of the kind " + shown(kind));
        };
    }

    /**
     * Writes a batch's result, refusing an issue beyond the contract's bounds.
     *
     * @param result the result
     * @return {@code BatchResult}
     */
    static Map<String, Object> batchResult(final BatchResult result) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("batch", result.batch().value());
        switch (result) {
            case BatchResult.Written written -> {
                out.put("kind", "written");
                out.put("commands", all(written.commands(), IssuesWire::commandResult));
                final Map<String, String> created = new TreeMap<>();
                written.created().forEach((local, ref) -> created.put(local.value(), ref.value()));
                out.put("created", allEntries(created, each -> each));
                final Map<String, String> comments = new TreeMap<>();
                written.comments().forEach((id, ref) -> comments.put(id.value(), ref.value()));
                out.put("comments", allEntries(comments, each -> each));
                out.put("issues", all(written.issues(), IssuesWire::issue));
            }
            case BatchResult.Conflict conflict -> {
                out.put("kind", "conflict");
                final Map<String, List<Part>> changed = new TreeMap<>();
                conflict.changed().forEach((ref, parts) -> changed.put(ref.value(), sorted(parts)));
                out.put("changed", allEntries(changed, parts -> all(parts, IssuesWire::part)));
                out.put("issues", all(conflict.issues(), IssuesWire::issue));
            }
            case BatchResult.NotWritten notWritten -> {
                out.put("kind", "notWritten");
                put(
                        out,
                        "command",
                        notWritten.command() == null ? null : notWritten.command().value());
                out.put("why", failure(notWritten.why()));
            }
        }
        return out;
    }

    /**
     * Reads a batch's result.
     *
     * @param value the {@code BatchResult}
     * @return the result
     */
    static BatchResult batchResult(final Object value) {
        final Map<String, Object> in = object(value, "batch result");
        final BatchId batch = made("a batch id", () -> new BatchId(text(in, "batch")));
        final String kind = text(in, "kind");
        return made(
                "batch result",
                () ->
                        switch (kind) {
                            case "written" -> written(in, batch);
                            case "conflict" -> conflict(in, batch);
                            case "notWritten" -> {
                                final @Nullable String command = optionalText(in, "command");
                                yield new BatchResult.NotWritten(
                                        batch,
                                        command == null ? null : new CommandId(command),
                                        failure(required(in, "why")));
                            }
                            default -> throw malformed("a batch result of the kind " + shown(kind));
                        });
    }

    private static BatchResult written(final Map<String, Object> in, final BatchId batch) {
        final Map<LocalId, IssueRef> created = new LinkedHashMap<>();
        eachEntry(in, "created", each -> reference(string(each, "created")))
                .forEach((local, ref) -> created.put(new LocalId(local), ref));
        final Map<CommandId, CommentRef> comments = new LinkedHashMap<>();
        eachEntry(in, "comments", each -> new CommentRef(string(each, "comments")))
                .forEach((command, ref) -> comments.put(new CommandId(command), ref));
        return new BatchResult.Written(
                batch,
                each(in, "commands", IssuesWire::commandResult),
                created,
                comments,
                each(in, "issues", IssuesWire::issue));
    }

    private static BatchResult conflict(final Map<String, Object> in, final BatchId batch) {
        final Map<IssueRef, Set<Part>> changed = new LinkedHashMap<>();
        eachEntry(
                        in,
                        "changed",
                        each -> {
                            if (!(each instanceof List<?> parts)) {
                                throw malformed("changed holds something that is no list");
                            }
                            final Set<Part> set = new java.util.LinkedHashSet<>();
                            for (final Object part : parts) {
                                if (part == null) {
                                    throw malformed("changed holds a null");
                                }
                                set.add(part(part));
                            }
                            return set;
                        })
                .forEach((ref, parts) -> changed.put(reference(ref), parts));
        return new BatchResult.Conflict(batch, changed, each(in, "issues", IssuesWire::issue));
    }

    // ---------------------------------------------------------------- what a reply carries

    /**
     * Reads the issues a reply carries.
     *
     * @param in the reply's parameters
     * @param name the member
     * @return the issues, bounded as {@link #issue(Object)} bounds them
     */
    static List<Issue> issues(final Map<String, Object> in, final String name) {
        return each(in, name, IssuesWire::issue);
    }

    /**
     * Writes an issue answered by the reference it was asked by.
     *
     * @param asked the reference asked
     * @param issue the issue
     * @return {@code Asked (asked, issue)}
     */
    static Map<String, Object> asked(final IssueRef asked, final Issue issue) {
        final Map<String, Object> out = new LinkedHashMap<>();
        out.put("asked", asked.value());
        out.put("issue", issue(issue));
        return out;
    }

    /**
     * Reads an issue answered by the reference it was asked by.
     *
     * @param value the {@code Asked}
     * @return the reference and the issue
     */
    static Map.Entry<IssueRef, Issue> asked(final Object value) {
        final Map<String, Object> in = object(value, "asked");
        return Map.entry(reference(text(in, "asked")), issue(required(in, "issue")));
    }

    /**
     * Writes the scopes of an unlisted read that failed.
     *
     * @param failed each scope and why
     * @return the map from scope to {@code Failure}
     */
    static Map<String, Object> failed(final Map<ScopeRef, Failure> failed) {
        final Map<String, Failure> byName = new TreeMap<>();
        failed.forEach((scope, why) -> byName.put(scope.value(), why));
        return allEntries(byName, IssuesWire::failure);
    }

    /**
     * Reads the scopes of an unlisted read that failed.
     *
     * @param in the reply's parameters
     * @param name the member
     * @return each scope and why
     */
    static Map<ScopeRef, Failure> failed(final Map<String, Object> in, final String name) {
        final Map<ScopeRef, Failure> out = new LinkedHashMap<>();
        eachEntry(in, name, IssuesWire::failure)
                .forEach((scope, why) -> out.put(made("a scope", () -> new ScopeRef(scope)), why));
        return out;
    }

    /**
     * Returns a failure with the token taken out of every text it holds.
     *
     * @param failure the failure
     * @param token the token lent for the call
     * @return the failure, the same one when no text held the token
     */
    static Failure scrubbed(final Failure failure, final String token) {
        final String message = IssuesProtocol.scrubbed(failure.message(), token);
        return switch (failure) {
            case Failure.RateLimited limited ->
                    new Failure.RateLimited(limited.retryAfter(), message);
            case Failure.CredentialRefused refused -> new Failure.CredentialRefused(message);
            case Failure.NotFound missing ->
                    new Failure.NotFound(IssuesProtocol.scrubbed(missing.what(), token), message);
            case Failure.NotSupported unsupported ->
                    new Failure.NotSupported(unsupported.capability(), message);
            case Failure.Invalid invalid -> new Failure.Invalid(invalid.part(), message);
            case Failure.Refused refused -> new Failure.Refused(refused.part(), message);
            case Failure.Unreachable unreachable -> new Failure.Unreachable(message);
            case Failure.NotLoaded notLoaded -> new Failure.NotLoaded(message);
            case Failure.Internal internal -> new Failure.Internal(message);
        };
    }

    // ---------------------------------------------------------------- the views' parameters

    /**
     * Writes what an {@code Issues} read is asked to read with the issues.
     *
     * @param related what to read with the issues
     * @return the wire names, in the enum's order
     */
    static List<Object> related(final Set<Related> related) {
        final List<Object> out = new ArrayList<>();
        for (final Related each : Related.values()) {
            if (related.contains(each)) {
                out.add(wire(each));
            }
        }
        return out;
    }

    /**
     * Reads what an {@code Issues} read is asked to read with the issues.
     *
     * @param in the call's parameters
     * @return the set
     */
    static Set<Related> related(final Map<String, Object> in) {
        final Set<Related> out = EnumSet.noneOf(Related.class);
        for (final Object each : list(in, "related")) {
            final String given = string(each, "related");
            Related found = null;
            for (final Related candidate : Related.values()) {
                if (wire(candidate).equals(given)) {
                    found = candidate;
                }
            }
            if (found == null) {
                throw malformed("related names " + shown(given));
            }
            out.add(found);
        }
        return out;
    }

    /**
     * Reads a list of issue references a call names.
     *
     * @param in the call's parameters
     * @param name the parameter
     * @return the references
     */
    static List<IssueRef> references(final Map<String, Object> in, final String name) {
        return each(in, name, IssuesWire::issueRef);
    }
}
