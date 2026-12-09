package org.fuin.porelo.issues.stub;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardOutcome;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueChanges;
import org.fuin.porelo.issues.api.IssueComment;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.IssuesContract;
import org.fuin.porelo.issues.api.IssuesReader;
import org.fuin.porelo.issues.api.IssuesService;
import org.fuin.porelo.issues.api.LabelChanges;
import org.fuin.porelo.issues.api.NewIssue;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.UnlistedList;
import org.fuin.porelo.issues.api.UnlistedPage;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.JsonException;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * An issue tracker adapter for acceptance runs: it describes the issues service alone and answers
 * every method of {@code org.fuin.porelo.Issues1} from a file instead of a tracker, read again on
 * every call, so a run moves an issue by writing the file. {@link StubIssues} describes the file
 * and what a write does.
 *
 * <p>The file is {@code answers.json} beside the executable, or what {@link #ANSWERS} names. It may
 * hold {@code leaveOut}, a list of the issues functions the stub does not serve; {@code read} is
 * mandatory, so naming it makes the describe fail.
 */
public final class StubIssuesReader implements BuildReader, IssuesReader {

    /** The adapter's name, as its describe gives it. */
    public static final String ADAPTER = "issues-stub";

    /** The environment variable that names the answers file. */
    public static final String ANSWERS = "PORELO_ISSUES_STUB_ANSWERS";

    private final Path answers;

    /** What the stub describes, read from its answers at the first ask and kept. */
    private @Nullable AdapterDescription described;

    /**
     * Constructor.
     *
     * @param answers The file to answer from.
     */
    public StubIssuesReader(final Path answers) {
        this.answers = answers;
    }

    /**
     * Runs the stub as an adapter executable.
     *
     * @param arguments {@code describe}, or {@code serve <socket>}.
     */
    public static void main(final String[] arguments) {
        final StubIssuesReader reader =
                new StubIssuesReader(
                        answers(
                                System.getenv(ANSWERS),
                                ProcessHandle.current().info().command().orElse(ADAPTER)));
        BuildMain.run(reader, arguments, List.of(new IssuesService(reader)));
    }

    /**
     * Returns where the answers are.
     *
     * @param named What {@link #ANSWERS} says, or {@code null}.
     * @param command The running executable.
     * @return The file.
     */
    static Path answers(final @Nullable String named, final String command) {
        if (named != null && !named.isBlank()) {
            return Path.of(named);
        }
        final Path parent = Path.of(command).toAbsolutePath().getParent();
        return (parent == null ? Path.of(".") : parent).resolve("answers.json");
    }

    /**
     * Describes the issues service with the functions the stub serves, less those its answers leave
     * out; answers not there yet leave none out. Read once, at the first ask, and kept.
     */
    @Override
    public synchronized AdapterDescription describe() {
        if (described == null) {
            described = describing();
        }
        return described;
    }

    private AdapterDescription describing() {
        final List<String> leftOut = new ArrayList<>();
        try {
            if (Json.parseExact(Files.readString(answers, StandardCharsets.UTF_8))
                            instanceof Map<?, ?> read
                    && read.get("leaveOut") instanceof List<?> listed) {
                listed.forEach(each -> leftOut.add(String.valueOf(each)));
            }
        } catch (NoSuchFileException ex) {
            // No answers yet: the stub describes everything it serves.
        } catch (IOException | JsonException ex) {
            throw new IllegalStateException(
                    answers.getFileName() + " cannot be read as the stub's answers", ex);
        }
        for (final String name : leftOut) {
            if (!StubIssues.FUNCTIONS.contains(name)) {
                throw new IllegalStateException(
                        "leaveOut names " + name + ", which is none of the issues functions");
            }
        }
        final String[] kept =
                StubIssues.FUNCTIONS.stream()
                        .filter(function -> !leftOut.contains(function))
                        .toArray(String[]::new);
        if (leftOut.contains("read")) {
            throw new IllegalStateException(
                    "leaveOut names read, which the issues service cannot be described without");
        }
        return AdapterDescription.of(
                ADAPTER,
                List.of(),
                AdapterDescription.Service.of(IssuesContract.ISSUES, List.of("token"), kept));
    }

    @Override
    public String head(final Target target, final String branch) {
        throw new UnsupportedOperationException("no build service is described");
    }

    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        throw new UnsupportedOperationException("no build service is described");
    }

    @Override
    public TrackerIssue issue(final ForgeAccess access, final String reference) {
        return new StubIssues(answers).issue(access, reference);
    }

    @Override
    public TrackerIssue create(final ForgeAccess access, final String scope, final NewIssue issue) {
        return new StubIssues(answers).create(access, scope, issue);
    }

    @Override
    public TrackerIssue edit(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        return new StubIssues(answers).edit(access, reference, changes, version);
    }

    @Override
    public IssueComment comment(
            final ForgeAccess access, final String reference, final String text) {
        return new StubIssues(answers).comment(access, reference, text);
    }

    @Override
    public CommentPage issueComments(
            final ForgeAccess access, final String reference, final @Nullable String cursor) {
        return new StubIssues(answers).comments(access, reference, cursor);
    }

    @Override
    public IssuePage board(
            final ForgeAccess access,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        return new StubIssues(answers).board(access, scope, which, board, cursor, since);
    }

    @Override
    public UnlistedPage unlisted(
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final Map<String, String> since,
            final @Nullable String cursor) {
        // Each list read whole or found unchanged, the read's pages cut from all of them in turn.
        final List<TrackerIssue> all = new ArrayList<>();
        final List<UnlistedList> lists = new ArrayList<>();
        for (final String scope : scopes) {
            try {
                final StubIssues issues = new StubIssues(answers);
                IssuePage page =
                        issues.board(
                                access, scope, BoardSide.UNLISTED, board, null, since.get(scope));
                if (page.unchanged()) {
                    lists.add(
                            new UnlistedList(scope, true, false, List.of(), page.changes(), null));
                    continue;
                }
                all.addAll(page.issues());
                while (page.cursor() != null) {
                    page =
                            issues.board(
                                    access, scope, BoardSide.UNLISTED, board, page.cursor(), null);
                    all.addAll(page.issues());
                }
                lists.add(new UnlistedList(scope, false, false, List.of(), page.changes(), null));
            } catch (final ForgeIssuesRefused refused) {
                lists.add(
                        new UnlistedList(
                                scope, false, false, List.of(), null, refused.reason().name()));
            }
        }
        final int from = cursor == null ? 0 : Integer.parseInt(cursor);
        final int to = Math.min(all.size(), from + IssuePage.MAX_ISSUES);
        final boolean last = to >= all.size();
        return new UnlistedPage(
                all.subList(Math.min(from, to), to),
                last ? null : String.valueOf(to),
                last ? lists : List.of());
    }

    @Override
    public List<@Nullable TrackerIssue> boardIssues(
            final ForgeAccess access, final String scope, final List<String> references) {
        return new StubIssues(answers).boardIssues(access, scope, references);
    }

    @Override
    public List<BoardOutcome> boardWrite(
            final ForgeAccess access, final String scope, final List<BoardChange> changes) {
        return new StubIssues(answers).boardWrite(access, scope, changes);
    }

    @Override
    public List<IssueLabel> labels(final ForgeAccess access, final String scope) {
        return new StubIssues(answers).labels(access, scope);
    }

    @Override
    public boolean addLabel(final ForgeAccess access, final String scope, final IssueLabel label) {
        return new StubIssues(answers).addLabel(access, scope, label);
    }

    @Override
    public boolean deleteLabel(final ForgeAccess access, final String scope, final String name) {
        return new StubIssues(answers).deleteLabel(access, scope, name);
    }

    @Override
    public @Nullable IssueLabel updateLabel(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        return new StubIssues(answers).updateLabel(access, scope, name, changes);
    }

    @Override
    public ReviewAccount account(final ForgeAccess access) {
        return new StubIssues(answers).account(access);
    }

    @Override
    public SignInGrant signIn(final String api, final @Nullable String clientId) {
        return new StubIssues(answers).signIn(api, clientId);
    }
}
