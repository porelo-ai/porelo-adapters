package org.fuin.porelo.issues.api;

import static org.fuin.porelo.issues.api.Parameters.accessAt;
import static org.fuin.porelo.issues.api.Parameters.api;
import static org.fuin.porelo.issues.api.Parameters.choice;
import static org.fuin.porelo.issues.api.Parameters.invalid;
import static org.fuin.porelo.issues.api.Parameters.optional;
import static org.fuin.porelo.issues.api.Parameters.required;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.jspecify.annotations.Nullable;

/**
 * The adapter's side of {@link IssuesProtocol#INTERFACE}, served beside other services or alone.
 */
public final class IssuesMethods {

    private static final String SERVICE = IssuesContract.ISSUES.name();

    private static final String IFACE = IssuesProtocol.INTERFACE;

    private IssuesMethods() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Serves the issues contract on the adapter's server.
     *
     * @param server The adapter's one server.
     * @param reader What answers.
     * @param description The adapter's describe, checked against {@link IssuesContract#ISSUES}; a
     *     call to a function it does not name is answered {@code NotSupported} without calling the
     *     reader.
     */
    public static void register(
            final VarlinkServer server,
            final IssuesReader reader,
            final AdapterDescription description) {
        server.serving(IFACE, IssuesContract.idl());

        server.method(
                IFACE,
                "SignIn",
                (parameters, replies) -> {
                    serving(description, "sign-in");
                    final String api = api(parameters);
                    final String clientId = optional(parameters, "clientId");
                    final SignInGrant grant =
                            answering("", false, () -> reader.signIn(api, clientId));
                    replies.last(grant.asMap());
                });

        server.method(
                IFACE,
                "Account",
                (parameters, replies) -> {
                    serving(description, "account");
                    final ForgeAccess access = accessAt(parameters);
                    final ReviewAccount account =
                            answering(access.token(), false, () -> reader.account(access));
                    replies.last(Map.of("id", account.id(), "login", account.login()));
                });

        server.method(
                IFACE,
                "Issue",
                (parameters, replies) -> {
                    serving(description, "read");
                    final ForgeAccess access = accessAt(parameters);
                    final String reference = reference(parameters);
                    final TrackerIssue issue =
                            answering(access.token(), false, () -> reader.issue(access, reference));
                    replies.last(Map.of("issue", answered(issue)));
                });

        server.method(
                IFACE,
                "Create",
                (parameters, replies) -> {
                    serving(description, "create");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final NewIssue issue =
                            shaped("issue", () -> IssuesWire.newIssue(parameters.get("issue")));
                    if (!IssuesProtocol.holds(issue)) {
                        throw invalid("issue");
                    }
                    final TrackerIssue created =
                            answering(
                                    access.token(),
                                    true,
                                    () -> reader.create(access, scope, issue));
                    replies.last(Map.of("issue", answered(created)));
                });

        server.method(
                IFACE,
                "Edit",
                (parameters, replies) -> {
                    serving(description, "edit");
                    final ForgeAccess access = accessAt(parameters);
                    final String reference = reference(parameters);
                    final String version = required(parameters, "version");
                    final IssueChanges changes =
                            shaped("changes", () -> IssuesWire.changes(parameters.get("changes")));
                    if (!IssuesProtocol.holds(changes)) {
                        throw invalid("changes");
                    }
                    final TrackerIssue edited =
                            answering(
                                    access.token(),
                                    true,
                                    () -> reader.edit(access, reference, changes, version));
                    replies.last(Map.of("issue", answered(edited)));
                });

        server.method(
                IFACE,
                "Comment",
                (parameters, replies) -> {
                    serving(description, "comment");
                    final ForgeAccess access = accessAt(parameters);
                    final String reference = reference(parameters);
                    final String text = required(parameters, "text");
                    if (!IssuesProtocol.fits(text)) {
                        throw invalid("text");
                    }
                    final IssueComment posted =
                            answering(
                                    access.token(),
                                    true,
                                    () -> reader.comment(access, reference, text));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("id", posted.id());
                    if (posted.url() != null) {
                        answer.put("url", posted.url());
                    }
                    replies.last(answer);
                });

        server.method(
                IFACE,
                "Comments",
                (parameters, replies) -> {
                    serving(description, "comment");
                    final ForgeAccess access = accessAt(parameters);
                    final String reference = reference(parameters);
                    final String cursor = cursor(parameters, "cursor");
                    final CommentPage page =
                            answering(
                                    access.token(),
                                    false,
                                    () -> reader.issueComments(access, reference, cursor));
                    final List<Object> comments = new ArrayList<>();
                    for (final TrackerComment each : page.comments()) {
                        comments.add(IssuesWire.comment(each));
                    }
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("comments", comments);
                    if (page.cursor() != null) {
                        answer.put("cursor", answeredCursor(page.cursor()));
                    }
                    replies.last(answer);
                });

        server.method(
                IFACE,
                "Board",
                (parameters, replies) -> {
                    serving(description, "board");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final BoardSide which = choice(parameters, "which", BoardSide.class);
                    final String board = optional(parameters, "board");
                    if (which == BoardSide.UNLISTED && board == null) {
                        throw invalid("board");
                    }
                    final String cursor = cursor(parameters, "cursor");
                    final String since = cursor(parameters, "since");
                    final IssuePage page =
                            answering(
                                    access.token(),
                                    false,
                                    () -> reader.board(access, scope, which, board, cursor, since));
                    final List<Object> issues = new ArrayList<>();
                    for (final TrackerIssue each : page.issues()) {
                        issues.add(answered(each));
                    }
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("issues", issues);
                    if (page.cursor() != null) {
                        answer.put("cursor", answeredCursor(page.cursor()));
                    }
                    answer.put("unchanged", Boolean.valueOf(page.unchanged()));
                    answer.put("delta", Boolean.valueOf(page.delta()));
                    answer.put("gone", page.gone());
                    if (page.changes() != null) {
                        answer.put("changes", answeredCursor(page.changes()));
                    }
                    if (page.fields() != null) {
                        final List<Object> fields = new ArrayList<>();
                        for (final BoardField each : page.fields()) {
                            fields.add(IssuesWire.field(each));
                        }
                        answer.put("fields", fields);
                    }
                    replies.last(answer);
                });

        server.method(
                IFACE,
                "Unlisted",
                (parameters, replies) -> {
                    serving(description, "board");
                    final ForgeAccess access = accessAt(parameters);
                    final String board = required(parameters, "board");
                    final List<String> scopes =
                            shaped("scopes", () -> IssuesWire.texts(parameters, "scopes"));
                    if (scopes.isEmpty()
                            || scopes.size() > IssuesProtocol.MAX_UNLISTED_SCOPES
                            || new java.util.HashSet<>(scopes).size() != scopes.size()) {
                        throw new VarlinkException(
                                IssuesProtocol.error(ForgeIssuesRefused.Reason.REFUSED),
                                Map.of("field", "scopes"));
                    }
                    final Map<String, String> since =
                            shaped("since", () -> IssuesWire.textMap(parameters, "since"));
                    for (final Map.Entry<String, String> each : since.entrySet()) {
                        if (!scopes.contains(each.getKey())
                                || !IssuesProtocol.isCursor(each.getValue())) {
                            throw new VarlinkException(
                                    IssuesProtocol.error(ForgeIssuesRefused.Reason.REFUSED),
                                    Map.of("field", "since"));
                        }
                    }
                    final String cursor = cursor(parameters, "cursor");
                    final UnlistedPage page =
                            answering(
                                    access.token(),
                                    false,
                                    () -> reader.unlisted(access, board, scopes, since, cursor));
                    if (page.cursor() == null && !answersEach(page.lists(), scopes)) {
                        throw failed("The adapter answered lists other than the scopes asked");
                    }
                    final List<Object> issues = new ArrayList<>();
                    for (final TrackerIssue each : page.issues()) {
                        issues.add(answered(each));
                    }
                    final List<Object> lists = new ArrayList<>();
                    for (final UnlistedList each : page.lists()) {
                        final Map<String, Object> list = new LinkedHashMap<>();
                        list.put("scope", each.scope());
                        list.put("unchanged", Boolean.valueOf(each.unchanged()));
                        list.put("delta", Boolean.valueOf(each.delta()));
                        list.put("gone", each.gone());
                        if (each.changes() != null) {
                            list.put("changes", answeredCursor(each.changes()));
                        }
                        if (each.refused() != null) {
                            list.put(
                                    "refused",
                                    plain(
                                            each.refused(),
                                            IssuesProtocol.MAX_CURSOR_CHARACTERS,
                                            "list's refusal",
                                            access.token()));
                        }
                        lists.add(list);
                    }
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    answer.put("issues", issues);
                    if (page.cursor() != null) {
                        answer.put("cursor", answeredCursor(page.cursor()));
                    }
                    answer.put("lists", lists);
                    replies.last(answer);
                });

        server.method(
                IFACE,
                "BoardIssues",
                (parameters, replies) -> {
                    serving(description, "board");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final List<String> references =
                            shaped("references", () -> IssuesWire.texts(parameters, "references"));
                    if (!IssuesProtocol.isBoardIssuesCount(references)) {
                        throw new VarlinkException(
                                IssuesProtocol.error(ForgeIssuesRefused.Reason.REFUSED),
                                Map.of("field", "references"));
                    }
                    for (final String each : references) {
                        if (!IssuesProtocol.isReference(each)) {
                            throw invalid("references");
                        }
                    }
                    final List<@Nullable TrackerIssue> issues =
                            answering(
                                    access.token(),
                                    false,
                                    () -> reader.boardIssues(access, scope, references));
                    replies.last(Map.of("issues", answeredBoardIssues(issues, references)));
                });

        server.method(
                IFACE,
                "BoardWrite",
                (parameters, replies) -> {
                    serving(description, "board");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final List<BoardChange> changes =
                            shaped(
                                    "changes",
                                    () ->
                                            IssuesWire.each(
                                                    parameters,
                                                    "changes",
                                                    IssuesWire::boardChange));
                    for (final BoardChange each : changes) {
                        if (!IssuesProtocol.isReference(each.reference())) {
                            throw invalid("changes");
                        }
                    }
                    if (changes.size() > IssuesProtocol.MAX_BOARD_CHANGES) {
                        throw failed(
                                "More than "
                                        + IssuesProtocol.MAX_BOARD_CHANGES
                                        + " board changes in one call");
                    }
                    final List<BoardOutcome> outcomes =
                            answering(
                                    access.token(),
                                    true,
                                    () -> reader.boardWrite(access, scope, changes));
                    final List<Object> answer = new ArrayList<>();
                    for (final BoardOutcome each : outcomes) {
                        answer.add(IssuesWire.outcome(each));
                    }
                    replies.last(Map.of("outcomes", answer));
                });

        server.method(
                IFACE,
                "Labels",
                (parameters, replies) -> {
                    serving(description, "labels");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final List<IssueLabel> labels =
                            answering(access.token(), false, () -> reader.labels(access, scope));
                    final List<Object> answer = new ArrayList<>();
                    for (final IssueLabel each : labels) {
                        answer.add(IssuesWire.label(each));
                    }
                    replies.last(Map.of("labels", answer));
                });

        server.method(
                IFACE,
                "AddLabel",
                (parameters, replies) -> {
                    serving(description, "labels");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final IssueLabel label =
                            shaped("label", () -> IssuesWire.label(parameters.get("label")));
                    final Boolean added =
                            answering(
                                    access.token(),
                                    true,
                                    () -> Boolean.valueOf(reader.addLabel(access, scope, label)));
                    replies.last(Map.of("added", added));
                });

        server.method(
                IFACE,
                "DeleteLabel",
                (parameters, replies) -> {
                    serving(description, "label-edit");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final String name = required(parameters, "name");
                    final Boolean deleted =
                            answering(
                                    access.token(),
                                    true,
                                    () -> Boolean.valueOf(reader.deleteLabel(access, scope, name)));
                    replies.last(Map.of("deleted", deleted));
                });

        server.method(
                IFACE,
                "UpdateLabel",
                (parameters, replies) -> {
                    serving(description, "label-edit");
                    final ForgeAccess access = accessAt(parameters);
                    final String scope = required(parameters, "scope");
                    final String name = required(parameters, "name");
                    final LabelChanges changes =
                            shaped(
                                    "changes",
                                    () -> IssuesWire.labelChanges(parameters.get("changes")));
                    final Optional<IssueLabel> updated =
                            answering(
                                    access.token(),
                                    true,
                                    () ->
                                            Optional.ofNullable(
                                                    reader.updateLabel(
                                                            access, scope, name, changes)));
                    final Map<String, Object> answer = new LinkedHashMap<>();
                    updated.ifPresent(label -> answer.put("label", IssuesWire.label(label)));
                    replies.last(answer);
                });
    }

    /**
     * A class that serves review and issues answers {@code account} and {@code sign-in} once, for
     * both, and refuses as the review contract does: a refusal the issues contract names alike
     * travels as its own, any other as the adapter's failure.
     */
    private static RuntimeException sharedRefusal(final ForgeReviewRefused ex) {
        for (final ForgeIssuesRefused.Reason reason : ForgeIssuesRefused.Reason.values()) {
            if (reason.wire().equals(ex.reason().wire())) {
                return reason == ForgeIssuesRefused.Reason.RATE_LIMITED
                        ? ForgeIssuesRefused.rateLimited(ex.retryAfterSeconds(), null)
                        : new ForgeIssuesRefused(reason);
            }
        }
        return new IllegalStateException(
                "The adapter answered an issues call with the review contract's "
                        + ex.reason().wire());
    }

    /** Answers {@code NotSupported} for a function the describe leaves out, before any call. */
    private static void serving(final AdapterDescription description, final String function) {
        if (!description.serves(SERVICE, function)) {
            throw notSupported(function);
        }
    }

    /** The contract's error for a function not served. */
    private static VarlinkException notSupported(final String function) {
        return new VarlinkException(
                IssuesContract.ISSUES.method(FunctionNotSupported.ERROR),
                Map.of("function", function));
    }

    /** The interface's {@code Failed} saying why; the message holds no token. */
    private static VarlinkException failed(final String message) {
        return new VarlinkException(IFACE + ".Failed", Map.of("message", message));
    }

    /** The interface's {@code Failed} for a failure of the adapter, without the lent token. */
    private static VarlinkException failed(final RuntimeException failure, final String token) {
        final String message = failure.getMessage();
        String said = message == null || message.isBlank() ? failure.getClass().getName() : message;
        if (!token.isEmpty()) {
            said = said.replace(token, "(token)");
        }
        return failed(said);
    }

    /** A refusal's text, without the token and within its bound, or the adapter's failure. */
    private static String plain(
            final @Nullable String text, final int most, final String what, final String token) {
        final String scrubbed = IssuesProtocol.scrubbed(String.valueOf(text), token);
        if (text == null || !IssuesProtocol.isPlain(scrubbed, most)) {
            throw failed(
                    "The adapter refused with a "
                            + what
                            + " that is no plain text of at most "
                            + most
                            + " characters");
        }
        return scrubbed;
    }

    /** A reference parameter, which must be one as the contract takes it. */
    private static String reference(final Map<String, Object> parameters) {
        final String reference = required(parameters, "reference");
        if (!IssuesProtocol.isReference(reference)) {
            throw invalid("reference");
        }
        return reference;
    }

    /** A cursor or change token the call may give: plain text of at most 256 characters. */
    private static @Nullable String cursor(
            final Map<String, Object> parameters, final String name) {
        final String cursor = optional(parameters, name);
        if (cursor != null && !IssuesProtocol.isCursor(cursor)) {
            throw invalid(name);
        }
        return cursor;
    }

    /** An issue the reader answered, on the wire if it holds to the contract's bounds. */
    private static Map<String, Object> answered(final TrackerIssue issue) {
        if (!IssuesProtocol.fits(issue.title(), issue.body())) {
            throw failed("The adapter answered an issue beyond 1 MiB");
        }
        if (!IssuesProtocol.holds(issue)) {
            throw failed("The adapter answered an issue naming no reference");
        }
        return IssuesWire.issue(issue);
    }

    /** Whether the lists answer each scope asked once, in the order asked. */
    private static boolean answersEach(final List<UnlistedList> lists, final List<String> scopes) {
        if (lists.size() != scopes.size()) {
            return false;
        }
        for (int index = 0; index < lists.size(); index++) {
            if (!lists.get(index).scope().equals(scopes.get(index))) {
                return false;
            }
        }
        return true;
    }

    /** A cursor or change token the reader answered, if it holds to the contract's bound. */
    private static String answeredCursor(final String cursor) {
        if (!IssuesProtocol.isCursor(cursor)) {
            throw failed("The adapter answered a cursor beyond its bound");
        }
        return cursor;
    }

    /**
     * The issues of one read of board issues on the wire, if the answer holds to the contract: at
     * least one and no more than asked, each a bound issue or {@code null}, and more than one only
     * within 1 MiB together.
     */
    private static List<@Nullable Object> answeredBoardIssues(
            final List<@Nullable TrackerIssue> issues, final List<String> references) {
        if (issues.isEmpty() || issues.size() > references.size()) {
            throw failed(
                    "The adapter answered "
                            + issues.size()
                            + " board issues for "
                            + references.size()
                            + " references");
        }
        final List<@Nullable Object> answer = new ArrayList<>();
        long bytes = 0;
        for (final @Nullable TrackerIssue each : issues) {
            if (each == null) {
                answer.add(null);
                continue;
            }
            bytes += each.title().getBytes(StandardCharsets.UTF_8).length;
            bytes += each.body().getBytes(StandardCharsets.UTF_8).length;
            if (answer.size() > 0 && bytes > IssuesProtocol.MAX_TEXT_BYTES) {
                throw failed("The adapter answered board issues beyond 1 MiB");
            }
            answer.add(answered(each));
        }
        return answer;
    }

    /** A structured parameter of the wrong shape is the caller's, answered InvalidParameter. */
    private static <T> T shaped(final String name, final Supplier<T> read) {
        try {
            return read.get();
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new VarlinkException(Parameters.INVALID, Map.of("parameter", name));
        }
    }

    /**
     * A refusal travels as the contract's error of that name, carrying only what it declares; any
     * other failure as {@code Failed}, without the token. A read cannot have an unknown outcome:
     * {@code WriteOutcomeUnknown} from one is the adapter's failure.
     */
    private static <T> T answering(
            final String token, final boolean writes, final Supplier<T> call) {
        try {
            try {
                return call.get();
            } catch (ForgeReviewRefused ex) {
                throw sharedRefusal(ex);
            }
        } catch (FunctionNotSupported ex) {
            throw notSupported(ex.function());
        } catch (ForgeIssuesRefused ex) {
            if (!writes
                    && (ex.reason() == ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN
                            || ex.reason() == ForgeIssuesRefused.Reason.CONFLICT)) {
                throw failed("The adapter answered a read with " + ex.reason().wire());
            }
            final Map<String, Object> said = new LinkedHashMap<>();
            switch (ex.reason()) {
                case RATE_LIMITED -> {
                    said.put("retryAfter", Long.valueOf(ex.retryAfterSeconds()));
                    final @Nullable String detail = IssuesProtocol.detail(ex.detail(), token);
                    if (detail != null) {
                        said.put("detail", detail);
                    }
                }
                case CONFLICT ->
                        said.put(
                                "version",
                                plain(
                                        ex.version(),
                                        IssuesProtocol.MAX_VERSION_CHARACTERS,
                                        "version",
                                        token));
                case REFUSED -> {
                    said.put(
                            "field",
                            plain(ex.field(), IssuesProtocol.MAX_FIELD_CHARACTERS, "field", token));
                    if (ex.reference() != null) {
                        final String made = IssuesProtocol.scrubbed(ex.reference(), token);
                        if (!IssuesProtocol.isReference(made)) {
                            throw failed("The adapter refused with a reference that is none");
                        }
                        said.put("reference", made);
                    }
                }
                default -> {}
            }
            throw new VarlinkException(IssuesProtocol.error(ex.reason()), said);
        } catch (VarlinkException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw failed(ex, token);
        }
    }
}
