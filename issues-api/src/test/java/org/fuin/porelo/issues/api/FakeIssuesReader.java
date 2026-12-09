package org.fuin.porelo.issues.api;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * An issue tracker adapter the tests serve in their own process with {@link IssuesMethods}: it
 * describes the issues service alone and answers every function with the fixed records below.
 *
 * <p>Its answers depend on the reference or scope a call names: {@code conflict} answers {@code
 * Conflict} at version {@code v9}, {@code refused} answers {@code Refused} for the step {@code
 * board} with the reference {@code T-7} made, {@code limited} a rate limit of 30 seconds, {@code
 * lost} {@code WriteOutcomeUnknown}, {@code gone} {@code NoSuchIssue}, {@code nowhere} {@code
 * NoSuchScope}, {@code leak} fails with the lent token in its message, {@code denied}, {@code
 * conflict-leak} and {@code refused-leak} refuse with the token in the field, the version and the
 * reference made, {@code huge} answers a body of more than 1 MiB, {@code long} a cursor of 257
 * characters and {@code badref} an issue whose reference is none. A read of board issues answers
 * {@code null} for the reference {@code gone}; in the scope {@code paged} it answers only the first
 * issue, in {@code over} one more than asked and in {@code huge} issues of more than 1 MiB
 * together. Every call is a line in the file {@link #LOG} names, the records it got as their text,
 * never the token; a test running it in its own process reads {@link #called} instead.
 */
public class FakeIssuesReader implements IssuesReader {

    /** The environment variable naming the file every call is written to. */
    public static final String LOG = "FAKE_ISSUES_LOG";

    /** Every function of the issues service. */
    public static final List<String> EVERY =
            List.of(
                    "read",
                    "create",
                    "edit",
                    "comment",
                    "board",
                    "labels",
                    "label-edit",
                    "account",
                    "sign-in");

    /** The issue every read answers, each member given. */
    public static final TrackerIssue ISSUE =
            new TrackerIssue(
                    "T-1",
                    "https://tracker.example/T-1",
                    "Make the start read an issue",
                    "The **body**.",
                    "open",
                    List.of("completed", "not planned"),
                    "Feature",
                    List.of("bug", "core"),
                    List.of("octo"),
                    Map.of("Size", "L"),
                    "T-0",
                    List.of("T-2", "T-3"),
                    List.of("T-4"),
                    "v1",
                    "2026-01-01T00:00:00Z",
                    "octo",
                    TrackerIssue.Standing.MEMBER,
                    Boolean.FALSE,
                    null,
                    Map.of("Size", "2026-01-01T00:00:00Z"),
                    "https://tracker.example/o/r",
                    Long.valueOf(1));

    /** The issue as small as the contract allows: every optional member absent. */
    public static final TrackerIssue BARE =
            new TrackerIssue(
                    "PROJ-12",
                    "https://tracker.example/PROJ-12",
                    "Bare",
                    "",
                    "To Do",
                    List.of(),
                    null,
                    List.of(),
                    List.of(),
                    Map.of(),
                    null,
                    List.of(),
                    List.of(),
                    "7",
                    "2026-01-02T00:00:00Z",
                    null,
                    null,
                    null,
                    null,
                    Map.of(),
                    "PROJ",
                    null);

    /** The first page of a board: the field definitions and the next page's cursor. */
    public static final IssuePage FIRST =
            new IssuePage(
                    List.of(ISSUE, BARE),
                    "page-2",
                    false,
                    null,
                    List.of(
                            new BoardField(
                                    "Status", BoardField.Kind.SELECT, List.of("Todo", "Done")),
                            new BoardField("Estimate", BoardField.Kind.NUMBER, List.of())));

    /** The last page of a board: no cursor, and the board's change token. */
    public static final IssuePage LAST =
            new IssuePage(List.of(BARE), null, false, "changes-1", null);

    /** The page asked with the change token of {@link #LAST}: unchanged. */
    public static final IssuePage UNCHANGED =
            new IssuePage(List.of(), null, true, "changes-1", null);

    /** The page asked with an older change token: one issue changed, one gone. */
    public static final IssuePage DELTA =
            new IssuePage(List.of(BARE), null, false, true, List.of("T-9"), "changes-2", null);

    /** An Unlisted read's one page: one list a delta, one unchanged, one refused alone. */
    public static final UnlistedPage LISTS =
            new UnlistedPage(
                    List.of(BARE),
                    null,
                    List.of(
                            new UnlistedList("o/a", false, true, List.of("T-8"), "list-a", null),
                            new UnlistedList("o/b", true, false, List.of(), "list-b", null),
                            new UnlistedList("o/c", false, false, List.of(), null, "gone")));

    /** The first page of an issue's comments. */
    public static final CommentPage COMMENTS =
            new CommentPage(
                    List.of(
                            new TrackerComment("c1", "First.", "octo", "2026-01-01T00:00:00Z"),
                            new TrackerComment("c2", "Second.", null, "2026-01-01T00:00:01Z")),
                    "comments-2");

    /** The scope's labels. */
    public static final List<IssueLabel> LABELS =
            List.of(
                    new IssueLabel("bug", "d73a4a", "Something is wrong"),
                    new IssueLabel("plain", null, null));

    private final List<String> described;

    /** Every call it got, with the records as their text. */
    public final List<String> called = new ArrayList<>();

    /** Serves every function. */
    public FakeIssuesReader() {
        this(EVERY);
    }

    /**
     * Serves the functions given.
     *
     * @param described The functions its describe names.
     */
    public FakeIssuesReader(final List<String> described) {
        this.described = List.copyOf(described);
    }

    /**
     * Returns the describe it is served with: the issues service alone, with the functions given.
     *
     * @return Its describe.
     */
    public AdapterDescription describe() {
        return AdapterDescription.of(
                "tracker",
                List.of(),
                AdapterDescription.Service.of(
                        IssuesContract.ISSUES, List.of("token"), described.toArray(String[]::new)));
    }

    @Override
    public TrackerIssue issue(final ForgeAccess access, final String reference) {
        log("issue " + reference);
        refuse(access, reference);
        if (reference.equals("huge")) {
            return withBody("x".repeat(IssuesProtocol.MAX_TEXT_BYTES + 1));
        }
        if (reference.equals("badref")) {
            return bare("bad ref", "");
        }
        return reference.equals(BARE.reference()) ? BARE : ISSUE;
    }

    @Override
    public TrackerIssue create(final ForgeAccess access, final String scope, final NewIssue issue) {
        log("create " + scope + " " + issue);
        refuse(access, scope);
        return ISSUE;
    }

    @Override
    public TrackerIssue edit(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        log("edit " + reference + " " + version + " " + changes);
        refuse(access, reference);
        return BARE;
    }

    @Override
    public IssueComment comment(
            final ForgeAccess access, final String reference, final String text) {
        log("comment " + reference + " " + text);
        refuse(access, reference);
        return reference.equals(BARE.reference())
                ? new IssueComment("c3", null)
                : new IssueComment("c3", "https://tracker.example/T-1#c3");
    }

    @Override
    public CommentPage issueComments(
            final ForgeAccess access, final String reference, final @Nullable String cursor) {
        log("comments " + reference + " " + cursor);
        refuse(access, reference);
        if (reference.equals("long")) {
            return new CommentPage(List.of(), "c".repeat(257));
        }
        return cursor == null ? COMMENTS : new CommentPage(List.of(), null);
    }

    @Override
    public IssuePage board(
            final ForgeAccess access,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        log("board " + scope + " " + which + " " + board + " " + cursor + " " + since);
        refuse(access, scope);
        if (scope.equals("long")) {
            return new IssuePage(List.of(), "c".repeat(257), false, null, null);
        }
        if (scope.equals("huge")) {
            final TrackerIssue half = withBody("x".repeat(IssuesProtocol.MAX_TEXT_BYTES / 2 + 1));
            return new IssuePage(List.of(half, half), null, false, null, null);
        }
        if ("changes-0".equals(since) && cursor == null) {
            return DELTA;
        }
        if (since != null && cursor == null) {
            return UNCHANGED;
        }
        return cursor == null ? FIRST : LAST;
    }

    @Override
    public UnlistedPage unlisted(
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final Map<String, String> since,
            final @Nullable String cursor) {
        log("unlisted " + board + " " + scopes + " " + since + " " + cursor);
        return LISTS;
    }

    @Override
    public List<@Nullable TrackerIssue> boardIssues(
            final ForgeAccess access, final String scope, final List<String> references) {
        log("boardIssues " + scope + " " + references);
        refuse(access, scope);
        final List<@Nullable TrackerIssue> issues = new ArrayList<>();
        for (final String reference : references) {
            if (scope.equals("huge")) {
                issues.add(bare(reference, "x".repeat(IssuesProtocol.MAX_TEXT_BYTES / 2 + 1)));
            } else if (reference.equals("gone")) {
                issues.add(null);
            } else if (reference.equals(ISSUE.reference())) {
                issues.add(ISSUE);
            } else if (reference.equals(BARE.reference())) {
                issues.add(BARE);
            } else {
                issues.add(bare(reference, ""));
            }
        }
        if (scope.equals("paged")) {
            return issues.subList(0, 1);
        }
        if (scope.equals("over")) {
            issues.add(BARE);
        }
        return issues;
    }

    @Override
    public List<BoardOutcome> boardWrite(
            final ForgeAccess access, final String scope, final List<BoardChange> changes) {
        log("boardWrite " + scope + " " + changes);
        refuse(access, scope);
        final List<BoardOutcome> outcomes = new ArrayList<>();
        for (final BoardChange change : changes) {
            outcomes.add(
                    switch (change.reference()) {
                        case "gone" ->
                                new BoardOutcome(
                                        change.reference(),
                                        BoardOutcome.Outcome.NO_SUCH_ISSUE,
                                        null);
                        case "refused" ->
                                new BoardOutcome(
                                        change.reference(), BoardOutcome.Outcome.REFUSED, "Size");
                        case "lost" ->
                                new BoardOutcome(
                                        change.reference(), BoardOutcome.Outcome.UNKNOWN, null);
                        default ->
                                new BoardOutcome(
                                        change.reference(), BoardOutcome.Outcome.DONE, null);
                    });
        }
        return outcomes;
    }

    @Override
    public List<IssueLabel> labels(final ForgeAccess access, final String scope) {
        log("labels " + scope);
        refuse(access, scope);
        return LABELS;
    }

    @Override
    public boolean addLabel(final ForgeAccess access, final String scope, final IssueLabel label) {
        log("addLabel " + scope + " " + label);
        refuse(access, scope);
        return !label.name().equals("bug");
    }

    @Override
    public boolean deleteLabel(final ForgeAccess access, final String scope, final String name) {
        log("deleteLabel " + scope + " " + name);
        refuse(access, scope);
        return LABELS.stream().anyMatch(each -> each.name().equals(name));
    }

    @Override
    public @Nullable IssueLabel updateLabel(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        log("updateLabel " + scope + " " + name + " " + changes);
        refuse(access, scope);
        final IssueLabel was =
                LABELS.stream().filter(each -> each.name().equals(name)).findFirst().orElse(null);
        if (was == null) {
            return null;
        }
        final String renamed = changes.name();
        if (renamed != null
                && !renamed.equals(name)
                && LABELS.stream().anyMatch(each -> each.name().equals(renamed))) {
            throw ForgeIssuesRefused.refused("name", null);
        }
        final String description = changes.description();
        return new IssueLabel(
                renamed == null ? was.name() : renamed,
                changes.color() == null ? was.color() : changes.color(),
                description == null
                        ? was.description()
                        : description.isEmpty() ? null : description);
    }

    @Override
    public ReviewAccount account(final ForgeAccess access) {
        log("account");
        return new ReviewAccount("77", "octo");
    }

    @Override
    public SignInGrant signIn(final String api, final @Nullable String clientId) {
        log("signIn " + api + " " + clientId);
        return new SignInGrant(
                SignInGrant.Kind.DEVICE,
                "https://tracker.example/device",
                "https://tracker.example/token",
                clientId,
                "issues");
    }

    private static TrackerIssue withBody(final String body) {
        return bare(BARE.reference(), body);
    }

    private static TrackerIssue bare(final String reference, final String body) {
        return new TrackerIssue(
                reference,
                BARE.url(),
                BARE.title(),
                body,
                BARE.state(),
                List.of(),
                null,
                List.of(),
                List.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                BARE.version(),
                BARE.updated(),
                null,
                null,
                null,
                null,
                Map.of(),
                BARE.scope(),
                null);
    }

    private static void refuse(final ForgeAccess access, final String named) {
        switch (named) {
            case "conflict" -> throw ForgeIssuesRefused.conflict("v9");
            case "refused" -> throw ForgeIssuesRefused.refused("board", "T-7");
            case "limited" ->
                    throw ForgeIssuesRefused.rateLimited(
                            30, "You have exceeded a secondary rate limit.");
            case "lost" ->
                    throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
            case "gone" -> throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
            case "nowhere" -> throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
            case "denied" -> throw ForgeIssuesRefused.refused("denied " + access.token(), null);
            case "conflict-leak" -> throw ForgeIssuesRefused.conflict("v-" + access.token());
            case "refused-leak" -> throw ForgeIssuesRefused.refused("board", "T-" + access.token());
            case "leak" ->
                    throw new IllegalStateException(
                            "the tracker said " + access.token() + " is no good");
            default -> {}
        }
    }

    private void log(final String line) {
        called.add(line);
        final String file = System.getenv(LOG);
        if (file == null) {
            return;
        }
        try {
            Files.writeString(
                    Path.of(file),
                    line + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /**
     * Returns the functions given less those named.
     *
     * @param left The functions to leave out.
     * @return The rest, in the contract's order.
     */
    public static List<String> without(final String... left) {
        return EVERY.stream().filter(each -> !Arrays.asList(left).contains(each)).toList();
    }
}
