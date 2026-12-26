package org.fuin.porelo.issues.api;

import java.math.BigDecimal;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.contracts.base.UnreadableException;
import org.fuin.porelo.contracts.http.ContractException;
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
import org.fuin.porelo.issues.api.model.Priority;
import org.fuin.porelo.issues.api.model.Schema;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.model.Version;
import org.fuin.porelo.issues.api.view.Related;
import org.jspecify.annotations.Nullable;

/** The mapping between the interface's types and the records of the contract {@code Issues}. */
final class IssuesWire {

    /** The most a write may be given, which keeps a wrong value from holding a call for ever. */
    private static final Duration MOST_WITHIN = Duration.ofDays(1);

    private IssuesWire() {
        throw new UnsupportedOperationException("Utility class");
    }

    // ---------------------------------------------------------------- helpers

    private static BuildReaderException malformed(final String message) {
        return new BuildReaderException("malformed: " + message);
    }

    /** Makes a value, a refusal of its own type being a malformed answer or request. */
    private static <T> T made(final String what, final Supplier<T> make) {
        try {
            return make.get();
        } catch (IllegalArgumentException | DateTimeException | ArithmeticException ex) {
            throw malformed(what + " holds a value its type refuses: " + ex.getMessage());
        }
    }

    private static <T> T required(final @Nullable T value, final String name) {
        if (value == null) {
            throw malformed(name + " is missing");
        }
        return value;
    }

    /**
     * Maps every entry of a list.
     *
     * @param values the entries
     * @param map maps one
     * @param <A> what an entry is
     * @param <B> what it becomes
     * @return the mapped entries, in the same order
     */
    static <A, B> List<B> each(final List<A> values, final Function<? super A, ? extends B> map) {
        final List<B> out = new ArrayList<>();
        for (final A value : values) {
            out.add(map.apply(value));
        }
        return out;
    }

    /**
     * Returns the name of a constant on the wire.
     *
     * @param constant the constant
     * @return its name in lower camel case
     */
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

    /** Finds the constant of a contract's enumeration that has the name of one of ours. */
    private static <E> E word(final Enum<?> constant, final Function<String, @Nullable E> byText) {
        final @Nullable E word = byText.apply(wire(constant));
        if (word == null) {
            throw new IllegalStateException("The contract has no word " + wire(constant));
        }
        return word;
    }

    private static <E extends Enum<E>> E constant(final String given, final Class<E> type) {
        for (final E each : type.getEnumConstants()) {
            if (wire(each).equals(given)) {
                return each;
            }
        }
        throw malformed("no " + type.getSimpleName() + ": " + shown(given));
    }

    private static String shown(final String given) {
        return given.length() > 40 ? given.substring(0, 40) + "..." : given;
    }

    private static @Nullable String text(final @Nullable Object value) {
        return value == null ? null : value.toString();
    }

    // ---------------------------------------------------------------- access, board, time

    /**
     * Writes an access.
     *
     * @param access the access
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.Access access(final Access access) {
        return new org.fuin.porelo.contracts.adapter.issues.Access(
                text(access.api()), access.token());
    }

    /**
     * Reads an access.
     *
     * @param in the record
     * @return the access
     */
    static Access access(final org.fuin.porelo.contracts.adapter.issues.Access in) {
        final @Nullable String api = in.api();
        return made("access", () -> new Access(api == null ? null : URI.create(api), in.token()));
    }

    /**
     * Reads a board's reference.
     *
     * @param given its text
     * @return the reference
     */
    static BoardRef board(final String given) {
        return made("board", () -> new BoardRef(given));
    }

    /**
     * Reads a scope's reference.
     *
     * @param given its text
     * @return the reference
     */
    static ScopeRef scope(final String given) {
        return made("a scope", () -> new ScopeRef(given));
    }

    /**
     * Writes the time a write is given.
     *
     * @param within the time
     * @return its milliseconds, at least 1
     */
    static long withinMillis(final Duration within) {
        return Math.max(1, within.toMillis());
    }

    /**
     * Reads the time a write is given.
     *
     * @param millis its milliseconds
     * @return the time
     */
    static Duration within(final long millis) {
        if (millis < 1 || millis > MOST_WITHIN.toMillis()) {
            throw malformed("withinMillis is not between 1 and " + MOST_WITHIN.toMillis());
        }
        return Duration.ofMillis(millis);
    }

    // ---------------------------------------------------------------- tokens and references

    /**
     * Reads a change token.
     *
     * @param given its text
     * @return the token
     */
    static ChangeToken token(final String given) {
        if (!IssuesProtocol.isCursor(given)) {
            throw malformed("a change token is plain text of 1 to 256 characters");
        }
        return new ChangeToken(given);
    }

    /**
     * Reads an issue's reference.
     *
     * @param given its text
     * @return the reference
     */
    static IssueRef reference(final String given) {
        if (!IssuesProtocol.isReference(given)) {
            throw malformed("an issue reference is 1 to 200 characters without white space or :@,");
        }
        return new IssueRef(given);
    }

    private static FieldName fieldName(final String given) {
        return made("a field name", () -> new FieldName(given));
    }

    private static @Nullable Instant instant(final @Nullable String given) {
        return given == null ? null : Instant.parse(given);
    }

    // ---------------------------------------------------------------- the model

    /**
     * Writes an author.
     *
     * @param author the author
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.Author author(final Author author) {
        return new org.fuin.porelo.contracts.adapter.issues.Author(
                author.name(),
                word(author.standing(), org.fuin.porelo.contracts.adapter.issues.Standing::of));
    }

    /**
     * Reads an author.
     *
     * @param in the record
     * @return the author
     */
    static Author author(final org.fuin.porelo.contracts.adapter.issues.Author in) {
        return new Author(in.name(), constant(in.standing().text(), Author.Standing.class));
    }

    /**
     * Writes a field's value.
     *
     * @param value the value
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.FieldValue fieldValue(final FieldValue value) {
        return switch (value) {
            case FieldValue.Text text ->
                    new org.fuin.porelo.contracts.adapter.issues.FieldValue(
                            org.fuin.porelo.contracts.adapter.issues.FieldValueKind.TEXT,
                            text.value());
            case FieldValue.Number number ->
                    new org.fuin.porelo.contracts.adapter.issues.FieldValue(
                            org.fuin.porelo.contracts.adapter.issues.FieldValueKind.NUMBER,
                            number.value().toPlainString());
            case FieldValue.Option option ->
                    new org.fuin.porelo.contracts.adapter.issues.FieldValue(
                            org.fuin.porelo.contracts.adapter.issues.FieldValueKind.OPTION,
                            option.name());
            case FieldValue.Date date ->
                    new org.fuin.porelo.contracts.adapter.issues.FieldValue(
                            org.fuin.porelo.contracts.adapter.issues.FieldValueKind.DATE,
                            date.value().toString());
            case FieldValue.Iteration iteration ->
                    new org.fuin.porelo.contracts.adapter.issues.FieldValue(
                            org.fuin.porelo.contracts.adapter.issues.FieldValueKind.ITERATION,
                            iteration.title());
        };
    }

    /**
     * Reads a field's value.
     *
     * @param in the record
     * @return the value
     */
    static FieldValue fieldValue(final org.fuin.porelo.contracts.adapter.issues.FieldValue in) {
        final String given = in.value();
        return made(
                "field value",
                () ->
                        switch (in.kind()) {
                            case TEXT -> new FieldValue.Text(given);
                            case NUMBER -> new FieldValue.Number(new BigDecimal(given));
                            case OPTION -> new FieldValue.Option(given);
                            case DATE -> new FieldValue.Date(LocalDate.parse(given));
                            case ITERATION -> new FieldValue.Iteration(given);
                        });
    }

    /**
     * Writes an issue.
     *
     * @param issue the issue
     * @return the record
     * @throws IllegalArgumentException when it is beyond what a reader takes
     */
    static org.fuin.porelo.contracts.adapter.issues.Issue issue(final Issue issue) {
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
        final Map<String, org.fuin.porelo.contracts.adapter.issues.FieldValue> fields =
                new TreeMap<>();
        issue.fields().forEach((name, value) -> fields.put(name.value(), fieldValue(value)));
        final Map<String, String> set = new TreeMap<>();
        issue.fieldsSet().forEach((name, time) -> set.put(name.value(), time.toString()));
        return org.fuin.porelo.contracts.adapter.issues.Issue.builder()
                .ref(issue.ref().value())
                .sortKey(issue.sortKey())
                .shortName(issue.shortName())
                .mention(issue.mention())
                .url(issue.url().toString())
                .scope(issue.scope().value())
                .version(issue.version().value())
                .updated(issue.updated().toString())
                .created(text(issue.created()))
                .author(issue.author() == null ? null : author(issue.author()))
                .title(issue.title())
                .body(issue.body())
                .type(issue.type())
                .open(issue.open())
                .closed(text(issue.closed()))
                .closeReason(
                        issue.closeReason() == null
                                ? null
                                : word(
                                        issue.closeReason(),
                                        org.fuin.porelo.contracts.adapter.issues.CloseReason::of))
                .assignees(issue.assignees())
                .labels(issue.labels())
                .parent(issue.parent() == null ? null : issue.parent().value())
                .children(each(issue.children(), IssueRef::value))
                .blockedBy(each(issue.blockedBy(), IssueRef::value))
                .onBoard(issue.onBoard())
                .archived(issue.archived())
                .column(issue.column())
                .movesTo(issue.movesTo())
                .fields(fields)
                .fieldsSet(set)
                .build();
    }

    /**
     * Reads an issue.
     *
     * @param in the record
     * @return the issue, its texts within 1 MiB and its references in their form
     */
    static Issue issue(final org.fuin.porelo.contracts.adapter.issues.Issue in) {
        if (!IssuesProtocol.fits(in.title(), in.body())) {
            throw malformed("an issue beyond 1 MiB");
        }
        final org.fuin.porelo.contracts.adapter.issues.@Nullable Author author = in.author();
        final org.fuin.porelo.contracts.adapter.issues.@Nullable CloseReason reason =
                in.closeReason();
        final @Nullable String parent = in.parent();
        return made(
                "issue",
                () -> {
                    final Map<FieldName, FieldValue> fields = new LinkedHashMap<>();
                    in.fields()
                            .forEach((name, each) -> fields.put(fieldName(name), fieldValue(each)));
                    final Map<FieldName, Instant> fieldsSet = new LinkedHashMap<>();
                    in.fieldsSet()
                            .forEach(
                                    (name, each) ->
                                            fieldsSet.put(fieldName(name), Instant.parse(each)));
                    return new Issue(
                            reference(in.ref()),
                            in.sortKey(),
                            in.shortName(),
                            in.mention(),
                            URI.create(in.url()),
                            new ScopeRef(in.scope()),
                            new Version(in.version()),
                            Instant.parse(in.updated()),
                            instant(in.created()),
                            author == null ? null : author(author),
                            in.title(),
                            in.body(),
                            in.type(),
                            in.open(),
                            instant(in.closed()),
                            reason == null ? null : constant(reason.text(), CloseReason.class),
                            in.assignees(),
                            in.labels(),
                            parent == null ? null : reference(parent),
                            each(in.children(), IssuesWire::reference),
                            each(in.blockedBy(), IssuesWire::reference),
                            in.onBoard(),
                            in.archived(),
                            in.column(),
                            in.movesTo(),
                            fields,
                            fieldsSet);
                });
    }

    /**
     * Writes a board's schema.
     *
     * @param schema the schema
     * @return the record, its capabilities in the enum's order
     */
    static org.fuin.porelo.contracts.adapter.issues.Schema schema(final Schema schema) {
        // An empty set that is no EnumSet cannot be copied into one.
        final EnumSet<Capability> offered = EnumSet.noneOf(Capability.class);
        offered.addAll(schema.capabilities());
        return new org.fuin.porelo.contracts.adapter.issues.Schema(
                schema.columns(),
                each(schema.fields(), IssuesWire::field),
                schema.types(),
                each(schema.scopes(), ScopeRef::value),
                each(
                        List.copyOf(offered),
                        each ->
                                word(
                                        each,
                                        org.fuin.porelo.contracts.adapter.issues.Capability::of)),
                new org.fuin.porelo.contracts.adapter.issues.TextLimits(
                        schema.limits().title(),
                        schema.limits().body(),
                        schema.limits().comment(),
                        wide(schema.limits().children()),
                        wide(schema.limits().blockers()),
                        wide(schema.limits().labels()),
                        wide(schema.limits().labelName()),
                        attachment(schema.limits().attachment())),
                schema.defaultLabels(),
                priority(schema.priority()));
    }

    /**
     * Reads a board's schema.
     *
     * @param in the record
     * @return the schema
     */
    static Schema schema(final org.fuin.porelo.contracts.adapter.issues.Schema in) {
        final Set<Capability> capabilities = EnumSet.noneOf(Capability.class);
        in.capabilities()
                .forEach(each -> capabilities.add(constant(each.text(), Capability.class)));
        return made(
                "schema",
                () ->
                        new Schema(
                                in.columns(),
                                each(in.fields(), IssuesWire::field),
                                in.types(),
                                each(in.scopes(), ScopeRef::new),
                                capabilities,
                                new Schema.Limits(
                                        Math.toIntExact(in.limits().title()),
                                        Math.toIntExact(in.limits().body()),
                                        Math.toIntExact(in.limits().comment()),
                                        narrow(in.limits().children()),
                                        narrow(in.limits().blockers()),
                                        narrow(in.limits().labels()),
                                        narrow(in.limits().labelName()),
                                        attachment(in.limits().attachment())),
                                in.defaultLabels(),
                                priority(in.priority())));
    }

    private static @Nullable Long wide(final @Nullable Integer limit) {
        return limit == null ? null : Long.valueOf(limit);
    }

    private static @Nullable Integer narrow(final @Nullable Long limit) {
        return limit == null ? null : Integer.valueOf(Math.toIntExact(limit));
    }

    private static org.fuin.porelo.contracts.adapter.issues.@Nullable PriorityField priority(
            final @Nullable Priority priority) {
        return priority == null
                ? null
                : new org.fuin.porelo.contracts.adapter.issues.PriorityField(
                        priority.field().value(),
                        new org.fuin.porelo.contracts.adapter.issues.PriorityOptions(
                                priority.highest(),
                                priority.high(),
                                priority.medium(),
                                priority.low(),
                                priority.lowest()));
    }

    private static @Nullable Priority priority(
            final org.fuin.porelo.contracts.adapter.issues.@Nullable PriorityField in) {
        return in == null
                ? null
                : new Priority(
                        new FieldName(in.field()),
                        in.options().highest(),
                        in.options().high(),
                        in.options().medium(),
                        in.options().low(),
                        in.options().lowest());
    }

    private static org.fuin.porelo.contracts.adapter.issues.Field field(final Field field) {
        return new org.fuin.porelo.contracts.adapter.issues.Field(
                field.name().value(),
                word(field.kind(), org.fuin.porelo.contracts.adapter.issues.FieldKind::of),
                field.options());
    }

    private static Field field(final org.fuin.porelo.contracts.adapter.issues.Field in) {
        return made(
                "field",
                () ->
                        new Field(
                                new FieldName(in.name()),
                                constant(in.kind().text(), Field.Kind.class),
                                in.options()));
    }

    /**
     * Writes a comment.
     *
     * @param comment the comment
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.Comment comment(final Comment comment) {
        return new org.fuin.porelo.contracts.adapter.issues.Comment(
                comment.ref().value(),
                text(comment.url()),
                comment.author() == null ? null : author(comment.author()),
                comment.written().toString(),
                comment.text());
    }

    /**
     * Reads a comment.
     *
     * @param in the record
     * @return the comment
     */
    static Comment comment(final org.fuin.porelo.contracts.adapter.issues.Comment in) {
        final @Nullable String url = in.url();
        final org.fuin.porelo.contracts.adapter.issues.@Nullable Author author = in.author();
        return made(
                "comment",
                () ->
                        new Comment(
                                new CommentRef(in.ref()),
                                url == null ? null : URI.create(url),
                                author == null ? null : author(author),
                                Instant.parse(in.written()),
                                in.text()));
    }

    /**
     * Writes a label.
     *
     * @param label the label
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.Label label(final Label label) {
        return new org.fuin.porelo.contracts.adapter.issues.Label(
                label.name(), label.color(), label.description());
    }

    /**
     * Reads a label.
     *
     * @param in the record
     * @return the label
     */
    static Label label(final org.fuin.porelo.contracts.adapter.issues.Label in) {
        return new Label(in.name(), in.color(), in.description());
    }

    /**
     * Writes a part of an issue.
     *
     * @param part the part
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.Part part(final Part part) {
        return switch (part) {
            case Part.Own own ->
                    new org.fuin.porelo.contracts.adapter.issues.Part(
                            word(own, org.fuin.porelo.contracts.adapter.issues.PartKind::of), null);
            case Part.BoardField board ->
                    new org.fuin.porelo.contracts.adapter.issues.Part(
                            org.fuin.porelo.contracts.adapter.issues.PartKind.BOARD_FIELD,
                            board.name().value());
        };
    }

    /**
     * Reads a part of an issue.
     *
     * @param in the record
     * @return the part
     */
    static Part part(final org.fuin.porelo.contracts.adapter.issues.Part in) {
        final @Nullable String field = in.field();
        if (in.kind() == org.fuin.porelo.contracts.adapter.issues.PartKind.BOARD_FIELD) {
            if (field == null) {
                throw malformed("a boardField part names no field");
            }
            return new Part.BoardField(fieldName(field));
        }
        if (field != null) {
            throw malformed("a part that is no boardField names a field");
        }
        return constant(in.kind().text(), Part.Own.class);
    }

    private static org.fuin.porelo.contracts.adapter.issues.@Nullable Part optionalPart(
            final @Nullable Part part) {
        return part == null ? null : part(part);
    }

    private static @Nullable Part optionalPart(
            final org.fuin.porelo.contracts.adapter.issues.@Nullable Part part) {
        return part == null ? null : part(part);
    }

    // ---------------------------------------------------------------- failures

    /**
     * Writes a failure that stands inside an answer.
     *
     * @param failure the failure
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.Failure failure(final Failure failure) {
        final org.fuin.porelo.contracts.adapter.issues.Failure.Builder out =
                org.fuin.porelo.contracts.adapter.issues.Failure.builder()
                        .message(failure.message());
        return switch (failure) {
            case Failure.RateLimited limited ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.FailureKind.RATE_LIMITED)
                            .retryAfter(seconds(limited.retryAfter()))
                            .build();
            case Failure.CredentialRefused refused ->
                    out.kind(
                                    org.fuin.porelo.contracts.adapter.issues.FailureKind
                                            .CREDENTIAL_REFUSED)
                            .build();
            case Failure.NotFound missing ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.FailureKind.NOT_FOUND)
                            .what(missing.what())
                            .build();
            case Failure.NotSupported unsupported ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.FailureKind.NOT_SUPPORTED)
                            .capability(wire(unsupported.capability()))
                            .build();
            case Failure.Invalid invalid ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.FailureKind.INVALID)
                            .part(optionalPart(invalid.part()))
                            .build();
            case Failure.Refused refused ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.FailureKind.REFUSED)
                            .part(optionalPart(refused.part()))
                            .build();
            case Failure.Unreachable unreachable ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.FailureKind.UNREACHABLE)
                            .build();
            case Failure.NotLoaded notLoaded ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.FailureKind.NOT_LOADED)
                            .build();
            case Failure.Internal internal ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.FailureKind.INTERNAL).build();
        };
    }

    /** Rounds up, so that nobody told to wait asks again too early. */
    private static long seconds(final Duration wait) {
        return wait.isNegative() ? 0 : wait.getSeconds() + (wait.getNano() > 0 ? 1 : 0);
    }

    /**
     * Reads a failure that stands inside an answer.
     *
     * @param in the record
     * @return the failure
     */
    static Failure failure(final org.fuin.porelo.contracts.adapter.issues.Failure in) {
        final String message = in.message();
        return made(
                "failure",
                () ->
                        switch (in.kind()) {
                            case RATE_LIMITED ->
                                    new Failure.RateLimited(
                                            Duration.ofSeconds(
                                                    nonNegative(
                                                            required(
                                                                    in.retryAfter(),
                                                                    "retryAfter"))),
                                            message);
                            case CREDENTIAL_REFUSED -> new Failure.CredentialRefused(message);
                            case NOT_FOUND ->
                                    new Failure.NotFound(required(in.what(), "what"), message);
                            case NOT_SUPPORTED ->
                                    new Failure.NotSupported(
                                            constant(
                                                    required(in.capability(), "capability"),
                                                    Capability.class),
                                            message);
                            case INVALID -> new Failure.Invalid(optionalPart(in.part()), message);
                            case REFUSED -> new Failure.Refused(optionalPart(in.part()), message);
                            case UNREACHABLE -> new Failure.Unreachable(message);
                            case NOT_LOADED -> new Failure.NotLoaded(message);
                            case INTERNAL -> new Failure.Internal(message);
                        });
    }

    private static long nonNegative(final long seconds) {
        if (seconds < 0) {
            throw malformed("retryAfter is negative");
        }
        return seconds;
    }

    /**
     * Writes the failure of a whole call.
     *
     * @param failure the failure
     * @return the contract's error of its case
     */
    static ContractException error(final Failure failure) {
        final String message = failure.message();
        return switch (failure) {
            case Failure.RateLimited limited ->
                    new org.fuin.porelo.contracts.adapter.issues.RateLimited(
                            seconds(limited.retryAfter()), message);
            case Failure.CredentialRefused refused ->
                    new org.fuin.porelo.contracts.adapter.issues.CredentialRefused(message);
            case Failure.NotFound missing ->
                    new org.fuin.porelo.contracts.adapter.issues.NotFound(missing.what(), message);
            case Failure.NotSupported unsupported ->
                    new org.fuin.porelo.contracts.adapter.issues.NotSupported(
                            null, wire(unsupported.capability()), message);
            case Failure.Invalid invalid ->
                    new org.fuin.porelo.contracts.adapter.issues.Invalid(
                            optionalPart(invalid.part()), message);
            case Failure.Refused refused ->
                    new org.fuin.porelo.contracts.adapter.issues.Refused(
                            optionalPart(refused.part()), message);
            case Failure.Unreachable unreachable ->
                    new org.fuin.porelo.contracts.adapter.issues.Unreachable(message);
            case Failure.NotLoaded notLoaded ->
                    new org.fuin.porelo.contracts.adapter.issues.NotLoaded(message);
            case Failure.Internal internal ->
                    new org.fuin.porelo.contracts.adapter.issues.Internal(message);
        };
    }

    /**
     * Reads the failure of a whole call.
     *
     * @param error the error's bare name
     * @param parameters what it carried
     * @return the failure, or {@code null} when the error is none of the interface's failures
     */
    static @Nullable Failure failure(
            final String error, final Map<String, @Nullable Object> parameters) {
        if (error.isEmpty()) {
            return null;
        }
        final String kind = Character.toLowerCase(error.charAt(0)) + error.substring(1);
        if (org.fuin.porelo.contracts.adapter.issues.FailureKind.of(kind) == null) {
            return null;
        }
        final Map<String, @Nullable Object> document = new LinkedHashMap<>(parameters);
        document.put("kind", kind);
        try {
            return failure(
                    org.fuin.porelo.contracts.adapter.issues.Failure.read(document).orThrow());
        } catch (UnreadableException ex) {
            // Its message names places alone, never what was sent.
            throw malformed("failure: " + ex.getMessage());
        }
    }

    /**
     * Writes the scopes of a read that failed.
     *
     * @param failed each scope and why
     * @return the map from scope to failure, in the scopes' order
     */
    static Map<String, org.fuin.porelo.contracts.adapter.issues.Failure> failed(
            final Map<ScopeRef, Failure> failed) {
        final Map<String, org.fuin.porelo.contracts.adapter.issues.Failure> out = new TreeMap<>();
        failed.forEach((scope, why) -> out.put(scope.value(), failure(why)));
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

    // ---------------------------------------------------------------- attachments

    private static org.fuin.porelo.contracts.adapter.issues.@Nullable AttachmentLimits attachment(
            final Schema.@Nullable Attachment limits) {
        return limits == null
                ? null
                : new org.fuin.porelo.contracts.adapter.issues.AttachmentLimits(
                        limits.attach(),
                        limits.image(),
                        limits.file(),
                        limits.images(),
                        limits.addresses(),
                        limits.removalNote());
    }

    private static Schema.@Nullable Attachment attachment(
            final org.fuin.porelo.contracts.adapter.issues.@Nullable AttachmentLimits in) {
        return in == null
                ? null
                : new Schema.Attachment(
                        in.attach(),
                        in.image(),
                        in.file(),
                        in.images(),
                        in.addresses(),
                        in.removalNote());
    }

    /**
     * Reads the path of a file handed over, absolute and written as it is: a text that only becomes
     * a normal path when it is read is refused.
     *
     * @param text The path as sent.
     * @return The path.
     * @throws TrackerException {@link Failure.Invalid} for any other text.
     */
    static Path path(final String text) {
        try {
            final Path path = Path.of(text);
            if (path.isAbsolute() && path.normalize().toString().equals(text)) {
                return path;
            }
        } catch (InvalidPathException ex) {
            // Answered as any other text that is no path.
        }
        throw new TrackerException(
                new Failure.Invalid(null, "The path is not absolute and normal"));
    }

    /**
     * Reads the address of an attachment.
     *
     * @param text The address as sent.
     * @return The address.
     * @throws TrackerException {@link Failure.NotFound} for a text that is no address, since no
     *     issue links it.
     */
    static URI address(final String text) {
        try {
            return new URI(text);
        } catch (URISyntaxException ex) {
            throw new TrackerException(
                    new Failure.NotFound("attachment", "The address of the attachment is none"));
        }
    }

    // ---------------------------------------------------------------- commands

    /**
     * Writes what names an issue in a batch.
     *
     * @param id the reference or the local id
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.IssueId issueId(final IssueId id) {
        return switch (id) {
            case IssueRef ref ->
                    new org.fuin.porelo.contracts.adapter.issues.IssueId(ref.value(), null);
            case LocalId local ->
                    new org.fuin.porelo.contracts.adapter.issues.IssueId(null, local.value());
        };
    }

    /**
     * Reads what names an issue in a batch.
     *
     * @param in the record
     * @return the reference or the local id
     */
    static IssueId issueId(final org.fuin.porelo.contracts.adapter.issues.IssueId in) {
        final @Nullable String ref = in.ref();
        final @Nullable String local = in.local();
        if (ref != null && local == null) {
            return reference(ref);
        }
        if (local != null && ref == null) {
            return made("a local id", () -> new LocalId(local));
        }
        throw malformed("an issue id sets exactly one of ref and local");
    }

    private static org.fuin.porelo.contracts.adapter.issues.Members members(
            final Members<String> members) {
        return switch (members) {
            case Members.Exactly<String> exactly ->
                    new org.fuin.porelo.contracts.adapter.issues.Members(exactly.all(), null, null);
            case Members.Changed<String> changed ->
                    new org.fuin.porelo.contracts.adapter.issues.Members(
                            null, changed.added(), changed.removed());
        };
    }

    private static org.fuin.porelo.contracts.adapter.issues.MembersOfIssues issueMembers(
            final Members<IssueId> members) {
        return switch (members) {
            case Members.Exactly<IssueId> exactly ->
                    new org.fuin.porelo.contracts.adapter.issues.MembersOfIssues(
                            each(exactly.all(), IssuesWire::issueId), null, null);
            case Members.Changed<IssueId> changed ->
                    new org.fuin.porelo.contracts.adapter.issues.MembersOfIssues(
                            null,
                            each(changed.added(), IssuesWire::issueId),
                            each(changed.removed(), IssuesWire::issueId));
        };
    }

    private static Members<String> members(
            final org.fuin.porelo.contracts.adapter.issues.@Nullable Members given) {
        final org.fuin.porelo.contracts.adapter.issues.Members in = required(given, "members");
        return members(in.exactly(), in.added(), in.removed(), each -> each, "members");
    }

    private static Members<IssueId> issueMembers(
            final org.fuin.porelo.contracts.adapter.issues.@Nullable MembersOfIssues given) {
        final org.fuin.porelo.contracts.adapter.issues.MembersOfIssues in =
                required(given, "issues");
        return members(in.exactly(), in.added(), in.removed(), IssuesWire::issueId, "issues");
    }

    private static <A, B> Members<B> members(
            final @Nullable List<A> exactly,
            final @Nullable List<A> added,
            final @Nullable List<A> removed,
            final Function<A, B> read,
            final String what) {
        if (exactly != null && added == null && removed == null) {
            return new Members.Exactly<>(each(exactly, read));
        }
        if (exactly == null && added != null && removed != null) {
            return new Members.Changed<>(each(added, read), each(removed, read));
        }
        throw malformed(what + " sets exactly, or added and removed, and nothing else");
    }

    private static org.fuin.porelo.contracts.adapter.issues.Position position(
            final Position position) {
        return switch (position) {
            case Position.First first ->
                    new org.fuin.porelo.contracts.adapter.issues.Position(
                            org.fuin.porelo.contracts.adapter.issues.PositionKind.FIRST, null);
            case Position.Last last ->
                    new org.fuin.porelo.contracts.adapter.issues.Position(
                            org.fuin.porelo.contracts.adapter.issues.PositionKind.LAST, null);
            case Position.Before before ->
                    new org.fuin.porelo.contracts.adapter.issues.Position(
                            org.fuin.porelo.contracts.adapter.issues.PositionKind.BEFORE,
                            issueId(before.issue()));
            case Position.After after ->
                    new org.fuin.porelo.contracts.adapter.issues.Position(
                            org.fuin.porelo.contracts.adapter.issues.PositionKind.AFTER,
                            issueId(after.issue()));
        };
    }

    private static Position position(
            final org.fuin.porelo.contracts.adapter.issues.@Nullable Position given) {
        final org.fuin.porelo.contracts.adapter.issues.Position in = required(given, "position");
        return switch (in.kind()) {
            case FIRST -> new Position.First();
            case LAST -> new Position.Last();
            case BEFORE -> new Position.Before(issueId(required(in.issue(), "issue")));
            case AFTER -> new Position.After(issueId(required(in.issue(), "issue")));
        };
    }

    private static LabelEdit labelEdit(
            final org.fuin.porelo.contracts.adapter.issues.@Nullable LabelEdit given) {
        final org.fuin.porelo.contracts.adapter.issues.LabelEdit in = required(given, "edit");
        return new LabelEdit(in.name(), in.color(), in.description());
    }

    private static org.fuin.porelo.contracts.adapter.issues.Command.Builder on(
            final Command command,
            final IssueId issue,
            final org.fuin.porelo.contracts.adapter.issues.CommandKind kind) {
        return org.fuin.porelo.contracts.adapter.issues.Command.builder()
                .id(command.id().value())
                .kind(kind)
                .issue(issueId(issue));
    }

    private static org.fuin.porelo.contracts.adapter.issues.Command.Builder in(
            final Command command,
            final ScopeRef scope,
            final org.fuin.porelo.contracts.adapter.issues.CommandKind kind) {
        return org.fuin.porelo.contracts.adapter.issues.Command.builder()
                .id(command.id().value())
                .kind(kind)
                .scope(scope.value());
    }

    /**
     * Writes a command.
     *
     * @param command the command
     * @return the record, which holds the members of its kind alone
     */
    static org.fuin.porelo.contracts.adapter.issues.Command command(final Command command) {
        final org.fuin.porelo.contracts.adapter.issues.Command.Builder out =
                switch (command) {
                    case Command.CreateIssue create ->
                            on(
                                            create,
                                            create.as(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .CREATE_ISSUE)
                                    .scope(create.scope().value())
                                    .text(create.title())
                                    .body(create.body())
                                    .type(create.type());
                    case Command.SetTitle set ->
                            on(
                                            set,
                                            set.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .SET_TITLE)
                                    .text(set.title());
                    case Command.SetBody set ->
                            on(
                                            set,
                                            set.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .SET_BODY)
                                    .text(set.body());
                    case Command.SetType set ->
                            on(
                                            set,
                                            set.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .SET_TYPE)
                                    .type(set.type());
                    case Command.Close close ->
                            on(
                                            close,
                                            close.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .CLOSE)
                                    .reason(
                                            word(
                                                    close.reason(),
                                                    org.fuin.porelo.contracts.adapter.issues
                                                                    .CloseReason
                                                            ::of));
                    case Command.Reopen reopen ->
                            on(
                                    reopen,
                                    reopen.issue(),
                                    org.fuin.porelo.contracts.adapter.issues.CommandKind.REOPEN);
                    case Command.SetAssignees set ->
                            on(
                                            set,
                                            set.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .SET_ASSIGNEES)
                                    .members(members(set.assignees()));
                    case Command.SetLabels set ->
                            on(
                                            set,
                                            set.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .SET_LABELS)
                                    .members(members(set.labels()));
                    case Command.SetParent set ->
                            on(
                                            set,
                                            set.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .SET_PARENT)
                                    .parent(set.parent() == null ? null : issueId(set.parent()));
                    case Command.SetChildren set ->
                            on(
                                            set,
                                            set.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .SET_CHILDREN)
                                    .issues(issueMembers(set.children()));
                    case Command.SetBlockers set ->
                            on(
                                            set,
                                            set.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .SET_BLOCKERS)
                                    .issues(issueMembers(set.blockedBy()));
                    case Command.PutOnBoard put ->
                            on(
                                    put,
                                    put.issue(),
                                    org.fuin.porelo.contracts.adapter.issues.CommandKind
                                            .PUT_ON_BOARD);
                    case Command.MoveTo move ->
                            on(
                                            move,
                                            move.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .MOVE_TO)
                                    .column(move.column());
                    case Command.Rank rank ->
                            on(
                                            rank,
                                            rank.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .RANK)
                                    .position(position(rank.position()));
                    case Command.SetField set ->
                            on(
                                            set,
                                            set.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .SET_FIELD)
                                    .field(set.field().value())
                                    .value(set.value() == null ? null : fieldValue(set.value()));
                    case Command.AddComment add ->
                            on(
                                            add,
                                            add.issue(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .ADD_COMMENT)
                                    .text(add.text());
                    case Command.CreateLabel create ->
                            in(
                                            create,
                                            create.scope(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .CREATE_LABEL)
                                    .label(label(create.label()));
                    case Command.UpdateLabel update ->
                            in(
                                            update,
                                            update.scope(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .UPDATE_LABEL)
                                    .name(update.name())
                                    .edit(
                                            new org.fuin.porelo.contracts.adapter.issues.LabelEdit(
                                                    update.edit().name(),
                                                    update.edit().color(),
                                                    update.edit().description()));
                    case Command.DeleteLabel delete ->
                            in(
                                            delete,
                                            delete.scope(),
                                            org.fuin.porelo.contracts.adapter.issues.CommandKind
                                                    .DELETE_LABEL)
                                    .name(delete.name());
                };
        return out.build();
    }

    /**
     * Reads a command.
     *
     * @param in the record
     * @return the command
     */
    static Command command(final org.fuin.porelo.contracts.adapter.issues.Command in) {
        final CommandId id = made("a command id", () -> new CommandId(in.id()));
        return made("a " + in.kind().text() + " command", () -> command(in, id));
    }

    private static Command command(
            final org.fuin.porelo.contracts.adapter.issues.Command in, final CommandId id) {
        return switch (in.kind()) {
            case CREATE_ISSUE -> {
                if (!(issue(in) instanceof LocalId as)) {
                    throw malformed("a createIssue names its local id as issue.local");
                }
                yield new Command.CreateIssue(
                        id,
                        as,
                        commandScope(in),
                        required(in.text(), "text"),
                        required(in.body(), "body"),
                        in.type());
            }
            case SET_TITLE -> new Command.SetTitle(id, issue(in), required(in.text(), "text"));
            case SET_BODY -> new Command.SetBody(id, issue(in), required(in.text(), "text"));
            case SET_TYPE -> new Command.SetType(id, issue(in), required(in.type(), "type"));
            case CLOSE ->
                    new Command.Close(
                            id,
                            issue(in),
                            constant(required(in.reason(), "reason").text(), CloseReason.class));
            case REOPEN -> new Command.Reopen(id, issue(in));
            case SET_ASSIGNEES -> new Command.SetAssignees(id, issue(in), members(in.members()));
            case SET_LABELS -> new Command.SetLabels(id, issue(in), members(in.members()));
            case SET_PARENT -> {
                final org.fuin.porelo.contracts.adapter.issues.@Nullable IssueId parent =
                        in.parent();
                yield new Command.SetParent(id, issue(in), parent == null ? null : issueId(parent));
            }
            case SET_CHILDREN -> new Command.SetChildren(id, issue(in), issueMembers(in.issues()));
            case SET_BLOCKERS -> new Command.SetBlockers(id, issue(in), issueMembers(in.issues()));
            case PUT_ON_BOARD -> new Command.PutOnBoard(id, issue(in));
            case MOVE_TO -> new Command.MoveTo(id, issue(in), required(in.column(), "column"));
            case RANK -> new Command.Rank(id, issue(in), position(in.position()));
            case SET_FIELD -> {
                final org.fuin.porelo.contracts.adapter.issues.@Nullable FieldValue value =
                        in.value();
                yield new Command.SetField(
                        id,
                        issue(in),
                        fieldName(required(in.field(), "field")),
                        value == null ? null : fieldValue(value));
            }
            case ADD_COMMENT -> new Command.AddComment(id, issue(in), required(in.text(), "text"));
            case CREATE_LABEL ->
                    new Command.CreateLabel(
                            id, commandScope(in), label(required(in.label(), "label")));
            case UPDATE_LABEL ->
                    new Command.UpdateLabel(
                            id,
                            commandScope(in),
                            required(in.name(), "name"),
                            labelEdit(in.edit()));
            case DELETE_LABEL ->
                    new Command.DeleteLabel(id, commandScope(in), required(in.name(), "name"));
        };
    }

    private static IssueId issue(final org.fuin.porelo.contracts.adapter.issues.Command in) {
        return issueId(required(in.issue(), "issue"));
    }

    private static ScopeRef commandScope(
            final org.fuin.porelo.contracts.adapter.issues.Command in) {
        return new ScopeRef(required(in.scope(), "scope"));
    }

    /**
     * Writes a batch.
     *
     * @param batch the batch
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.Batch batch(final Batch batch) {
        return new org.fuin.porelo.contracts.adapter.issues.Batch(
                batch.id().value(),
                each(batch.expectations(), IssuesWire::expectation),
                each(batch.commands(), IssuesWire::command));
    }

    /**
     * Reads a batch.
     *
     * @param in the record
     * @return the batch
     */
    static Batch batch(final org.fuin.porelo.contracts.adapter.issues.Batch in) {
        return made(
                "batch",
                () ->
                        new Batch(
                                new BatchId(in.id()),
                                each(in.expectations(), IssuesWire::expectation),
                                each(in.commands(), IssuesWire::command)));
    }

    private static org.fuin.porelo.contracts.adapter.issues.Expectation expectation(
            final Expectation expectation) {
        return new org.fuin.porelo.contracts.adapter.issues.Expectation(
                expectation.issue().value(),
                expectation.seen().value(),
                sorted(expectation.parts()));
    }

    private static Expectation expectation(
            final org.fuin.porelo.contracts.adapter.issues.Expectation in) {
        return made(
                "expectation",
                () ->
                        new Expectation(
                                reference(in.issue()),
                                new Version(in.seen()),
                                Set.copyOf(each(in.parts(), IssuesWire::part))));
    }

    /** Orders the parts of a set by their documents: a record's own text shows no value. */
    private static List<org.fuin.porelo.contracts.adapter.issues.Part> sorted(
            final Set<Part> parts) {
        return parts.stream()
                .map(IssuesWire::part)
                .sorted(Comparator.comparing(part -> part.toDocument().toString()))
                .toList();
    }

    // ---------------------------------------------------------------- results

    /**
     * Writes a command's result.
     *
     * @param result the result
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.CommandResult commandResult(
            final CommandResult result) {
        final org.fuin.porelo.contracts.adapter.issues.CommandResult.Builder out =
                org.fuin.porelo.contracts.adapter.issues.CommandResult.builder()
                        .command(result.command().value());
        return switch (result) {
            case CommandResult.Done done ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.CommandResultKind.DONE)
                            .build();
            case CommandResult.Unchanged unchanged ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.CommandResultKind.UNCHANGED)
                            .build();
            case CommandResult.Partly partly ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.CommandResultKind.PARTLY)
                            .why(failure(partly.why()))
                            .build();
            case CommandResult.Failed failed ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.CommandResultKind.FAILED)
                            .why(failure(failed.why()))
                            .build();
            case CommandResult.Unknown unknown ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.CommandResultKind.UNKNOWN)
                            .why(failure(unknown.why()))
                            .lookedUp(unknown.lookedUp())
                            .matches(unknown.matches())
                            .build();
            case CommandResult.NotSent notSent ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.CommandResultKind.NOT_SENT)
                            .build();
        };
    }

    /**
     * Reads a command's result.
     *
     * @param in the record
     * @return the result
     */
    static CommandResult commandResult(
            final org.fuin.porelo.contracts.adapter.issues.CommandResult in) {
        final CommandId command = made("a command id", () -> new CommandId(in.command()));
        return switch (in.kind()) {
            case DONE -> new CommandResult.Done(command);
            case UNCHANGED -> new CommandResult.Unchanged(command);
            case PARTLY -> new CommandResult.Partly(command, failure(required(in.why(), "why")));
            case FAILED -> new CommandResult.Failed(command, failure(required(in.why(), "why")));
            case UNKNOWN ->
                    new CommandResult.Unknown(
                            command,
                            failure(required(in.why(), "why")),
                            required(in.lookedUp(), "lookedUp"),
                            required(in.matches(), "matches"));
            case NOT_SENT -> new CommandResult.NotSent(command);
        };
    }

    /**
     * Writes a batch's result.
     *
     * @param result the result
     * @return the record
     */
    static org.fuin.porelo.contracts.adapter.issues.BatchResult batchResult(
            final BatchResult result) {
        final org.fuin.porelo.contracts.adapter.issues.BatchResult.Builder out =
                org.fuin.porelo.contracts.adapter.issues.BatchResult.builder()
                        .batch(result.batch().value());
        return switch (result) {
            case BatchResult.Written written -> {
                final Map<String, String> created = new TreeMap<>();
                written.created().forEach((local, ref) -> created.put(local.value(), ref.value()));
                final Map<String, String> comments = new TreeMap<>();
                written.comments().forEach((id, ref) -> comments.put(id.value(), ref.value()));
                yield out.kind(org.fuin.porelo.contracts.adapter.issues.BatchResultKind.WRITTEN)
                        .commands(each(written.commands(), IssuesWire::commandResult))
                        .created(created)
                        .comments(comments)
                        .issues(each(written.issues(), IssuesWire::issue))
                        .build();
            }
            case BatchResult.Conflict conflict -> {
                final Map<String, List<org.fuin.porelo.contracts.adapter.issues.Part>> changed =
                        new TreeMap<>();
                conflict.changed().forEach((ref, parts) -> changed.put(ref.value(), sorted(parts)));
                yield out.kind(org.fuin.porelo.contracts.adapter.issues.BatchResultKind.CONFLICT)
                        .changed(changed)
                        .issues(each(conflict.issues(), IssuesWire::issue))
                        .build();
            }
            case BatchResult.NotWritten not ->
                    out.kind(org.fuin.porelo.contracts.adapter.issues.BatchResultKind.NOT_WRITTEN)
                            .command(not.command() == null ? null : not.command().value())
                            .why(failure(not.why()))
                            .build();
        };
    }

    /**
     * Reads a batch's result.
     *
     * @param in the record
     * @return the result
     */
    static BatchResult batchResult(final org.fuin.porelo.contracts.adapter.issues.BatchResult in) {
        final BatchId batch = made("a batch id", () -> new BatchId(in.batch()));
        return made(
                "batch result",
                () ->
                        switch (in.kind()) {
                            case WRITTEN -> written(in, batch);
                            case CONFLICT -> conflict(in, batch);
                            case NOT_WRITTEN -> {
                                final @Nullable String command = in.command();
                                yield new BatchResult.NotWritten(
                                        batch,
                                        command == null ? null : new CommandId(command),
                                        failure(required(in.why(), "why")));
                            }
                        });
    }

    private static BatchResult written(
            final org.fuin.porelo.contracts.adapter.issues.BatchResult in, final BatchId batch) {
        final Map<LocalId, IssueRef> created = new LinkedHashMap<>();
        required(in.created(), "created")
                .forEach((local, ref) -> created.put(new LocalId(local), reference(ref)));
        final Map<CommandId, CommentRef> comments = new LinkedHashMap<>();
        required(in.comments(), "comments")
                .forEach((id, ref) -> comments.put(new CommandId(id), new CommentRef(ref)));
        return new BatchResult.Written(
                batch,
                each(required(in.commands(), "commands"), IssuesWire::commandResult),
                created,
                comments,
                each(required(in.issues(), "issues"), IssuesWire::issue));
    }

    private static BatchResult conflict(
            final org.fuin.porelo.contracts.adapter.issues.BatchResult in, final BatchId batch) {
        final Map<IssueRef, Set<Part>> changed = new LinkedHashMap<>();
        required(in.changed(), "changed")
                .forEach(
                        (ref, parts) ->
                                changed.put(
                                        reference(ref),
                                        new LinkedHashSet<>(each(parts, IssuesWire::part))));
        return new BatchResult.Conflict(
                batch, changed, each(required(in.issues(), "issues"), IssuesWire::issue));
    }

    // ---------------------------------------------------------------- the views' parameters

    /**
     * Writes what an {@code Issues} read is asked to read with the issues.
     *
     * @param related what to read with the issues
     * @return the contract's words, in the enum's order
     */
    static List<org.fuin.porelo.contracts.adapter.issues.Related> related(
            final Set<Related> related) {
        final List<org.fuin.porelo.contracts.adapter.issues.Related> out = new ArrayList<>();
        for (final Related each : Related.values()) {
            if (related.contains(each)) {
                out.add(word(each, org.fuin.porelo.contracts.adapter.issues.Related::of));
            }
        }
        return out;
    }

    /**
     * Reads what an {@code Issues} read is asked to read with the issues.
     *
     * @param given the contract's words
     * @return the set
     */
    static Set<Related> related(
            final List<org.fuin.porelo.contracts.adapter.issues.Related> given) {
        final Set<Related> out = EnumSet.noneOf(Related.class);
        given.forEach(each -> out.add(constant(each.text(), Related.class)));
        return out;
    }
}
