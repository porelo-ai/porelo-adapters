package org.fuin.porelo.build.github.tracker;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.build.github.issues.GitHubIssues;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.build.github.issues.References;
import org.fuin.porelo.build.http.Transport;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.Strictness;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.BoardField;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.IssueTracker;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.TrackerComment;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.Author;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Comment;
import org.fuin.porelo.issues.api.model.CommentRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * One GitHub project's board, reached with one access, as the commands-and-views interface serves
 * it. Every view is answered whole from the adapter's single-request reads: the board from its copy
 * kept across calls, the lists of its repositories by conditional reads, named issues a hundred a
 * request. Every issue is made by {@link IssueModel}, so its version is the same whichever view
 * read it.
 */
public final class GitHubIssueTracker implements IssueTracker {

    /** How long one call may take before Porelo's limits scale it, as the adapter's own calls. */
    private static final Duration CALL = Duration.ofSeconds(300);

    private final GitHubIssues issues;

    private final IssueCall.Maker calls;

    private final Pace pace;

    /** The access of each call: where GitHub is and the token lent at that moment. */
    private final Supplier<ForgeAccess> lent;

    private final BoardRef board;

    private final Caches caches;

    /** Waits for the soft refresh's second ask of GitHub's item filter. */
    private SoftRefresh.Sleeper sleeper = SoftRefresh.THREAD;

    /**
     * Lets a test run the soft refresh's second ask of the item filter without waiting.
     *
     * @param sleeper Waits.
     * @return This board.
     */
    GitHubIssueTracker waitingWith(final SoftRefresh.Sleeper sleeper) {
        this.sleeper = sleeper;
        return this;
    }

    /**
     * Opens a board. Nothing is sent yet.
     *
     * @param issues The adapter process's issues service, whose board copies and tokens are kept
     *     between calls.
     * @param calls Makes one call's clients, bound to its deadline.
     * @param pace The adapter process's pace of GitHub's rate limit.
     * @param access Where GitHub is and the token lent for the calls.
     * @param board The project's https address.
     */
    public GitHubIssueTracker(
            final GitHubIssues issues,
            final IssueCall.Maker calls,
            final Pace pace,
            final Access access,
            final BoardRef board) {
        this(issues, calls, pace, access, board, Caches.fromEnvironment(System.err::println));
    }

    /**
     * Opens a board on the caches given. Nothing is sent yet.
     *
     * @param issues The adapter process's issues service, which answers comments and labels.
     * @param calls Makes one call's clients, bound to its deadline.
     * @param pace The adapter process's pace of GitHub's rate limit.
     * @param access Where GitHub is and the token lent for the calls.
     * @param board The project's https address.
     * @param caches The adapter process's caches, one per project and credential.
     */
    public GitHubIssueTracker(
            final GitHubIssues issues,
            final IssueCall.Maker calls,
            final Pace pace,
            final Access access,
            final BoardRef board,
            final Caches caches) {
        this(issues, calls, pace, access.api(), access::token, board, caches);
    }

    /**
     * Opens a board in the caller's own process, wired as the adapter wires it: GitHub's REST and
     * GraphQL clients on the HTTP client given, each answer bounded and every request counted, one
     * pace of GitHub's rate limit, and the board's copies and the lists' marks kept under {@code
     * files}. Nothing is sent yet.
     *
     * @param apiBase GitHub's API, such as {@code https://api.github.com/}.
     * @param webBase GitHub's web address, such as {@code https://github.com/}.
     * @param http The HTTP client; GitHub's clients refuse one that follows redirects, so the token
     *     never leaves GitHub.
     * @param files A folder of the caller's own, kept between starts.
     * @param token Answers the token to lend at each call, so a renewed one is used at once.
     * @param board The project's https address.
     * @return The board.
     * @throws IllegalArgumentException When the HTTP client follows redirects, as GitHub's clients
     *     refuse it.
     */
    public static GitHubIssueTracker open(
            final URI apiBase,
            final URI webBase,
            final HttpClient http,
            final Path files,
            final Supplier<String> token,
            final BoardRef board) {
        final GitHub rest =
                new GitHubClient(apiBase, webBase, http, Strictness.LENIENT)
                        .withListener(CallMeter::heard)
                        .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
        final GitHubProjects projects =
                new GitHubGraphQl(apiBase, http, Strictness.LENIENT)
                        .withListener(CallMeter::heard)
                        .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
        final Clock clock = Clock.systemUTC();
        final Pace pace = new Pace(clock, LimitFactors.DEFAULT);
        final IssueCall.Maker calls =
                new IssueCall.Maker(
                        web -> rest, web -> projects, LimitFactors.DEFAULT.services(CALL), clock);
        return new GitHubIssueTracker(
                GitHubIssues.inFolder(calls, pace, files, System.err::println),
                calls,
                pace,
                webBase,
                token,
                board,
                Caches.inFolder(files, System.err::println));
    }

    private GitHubIssueTracker(
            final GitHubIssues issues,
            final IssueCall.Maker calls,
            final Pace pace,
            final @Nullable URI api,
            final Supplier<String> token,
            final BoardRef board,
            final Caches caches) {
        this.issues = issues;
        this.caches = caches;
        this.calls = calls;
        this.pace = pace;
        final String where = where(api);
        this.lent = () -> new ForgeAccess(where, token.get());
        this.board = board;
    }

    /**
     * Names the GitHub instance an access reaches; an access that names none reaches github.com.
     *
     * @param api The access's address, or null.
     * @return The instance's web address.
     */
    static String where(final @Nullable URI api) {
        return api == null ? "https://github.com/" : api.toString();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <R> R read(final View<R> view, final Progress progress) {
        final ForgeAccess access = lent.get();
        final String about =
                switch (view) {
                    case View.Comments comments -> comments.issue().value();
                    case View.Labels labels -> labels.scope().value();
                    default -> board.value();
                };
        try {
            return (R)
                    switch (view) {
                        case View.BoardSchema schema -> schema(access);
                        case View.WholeBoard whole -> wholeBoard(access, progress);
                        case View.Unlisted unlisted -> unlisted(access, progress);
                        case View.Issues named -> named(access, named, progress);
                        case View.ChangedSince changed -> changedSince(access, changed.since());
                        case View.Comments comments -> comments(access, comments);
                        case View.Labels labels -> labels(access, labels);
                    };
        } catch (final RuntimeException e) {
            throw Failures.of(e, about, access.token());
        }
    }

    @Override
    public List<BatchResult> execute(final List<Batch> batches) {
        final ForgeAccess access = lent.get();
        final Caches.Key key = key(access);
        final Cache cache = caches.cache(key);
        // One refresh or write of a board at a time, so each checks against the board as it is.
        synchronized (cache.refreshing()) {
            try {
                return write(access, key, cache, batches);
            } finally {
                caches.save(key, cache);
            }
        }
    }

    /** Brings the cache up to date, then writes the batches on it. */
    private List<BatchResult> write(
            final ForgeAccess access,
            final Caches.Key key,
            final Cache cache,
            final List<Batch> batches) {
        final IssueCall call;
        final ProjectFieldsRead fields;
        try {
            call = calls.start(access);
            final References.Project project = References.project(board.value());
            if (!cache.loaded()) {
                hardRefresh(access, key, cache, "a write found no cache", Progress.NONE);
            } else {
                // The quick check, then what moved: expectations are checked on the board as it is.
                SoftRefresh.run(call, pace, project, cache, sleeper);
            }
            final ProjectFieldsRead held = cache.fieldsRead();
            // A field or option the cache does not name is looked for on GitHub before refusing.
            fields =
                    Executor.holds(held, cache.issueFields(), batches)
                            ? held
                            : ProjectFieldsRead.read(call, project, pace);
        } catch (final RuntimeException e) {
            // Nothing was written yet: every batch is told why, none is guessed at.
            final TrackerException why = Failures.of(e, board.value(), access.token());
            final List<BatchResult> none = new ArrayList<>();
            for (final Batch batch : batches) {
                none.add(new BatchResult.NotWritten(batch.id(), null, why.failure()));
            }
            return none;
        }
        try {
            return Executor.execute(
                    call, pace, cache, References.project(board.value()).owner(), fields, batches);
        } catch (final RuntimeException e) {
            // A failure of the adapter's own after the first write: what was sent may stand, so
            // every command is answered unknown and every issue named is read again.
            Executor.named(batches).forEach(ref -> cache.markReadAgainByReference(ref.value()));
            System.err.println(
                    ("github write: the batches failed in the adapter, every command unknown: "
                                    + e.getClass().getName()
                                    + ": "
                                    + e.getMessage()
                                    + " at "
                                    + (e.getStackTrace().length == 0 ? "?" : e.getStackTrace()[0]))
                            .replace(access.token(), "<token>"));
            final List<BatchResult> unknown = new ArrayList<>();
            for (final Batch batch : batches) {
                unknown.add(
                        new BatchResult.Written(
                                batch.id(),
                                batch.commands().stream()
                                        .<CommandResult>map(
                                                command -> new CommandResult.Unknown(command.id()))
                                        .toList(),
                                Map.of(),
                                Map.of(),
                                List.of()));
            }
            return unknown;
        }
    }

    /** The board read whole, page by page, with the fields of its first page. */
    private record Whole(List<TrackerIssue> issues, List<BoardField> fields, ChangeToken token) {}

    private Whole whole(final ForgeAccess access, final Progress progress) {
        final List<TrackerIssue> read = new ArrayList<>();
        @Nullable List<BoardField> fields = null;
        @Nullable String cursor = null;
        IssuePage page;
        do {
            page = issues.board(access, board.value(), BoardSide.BOARD, null, cursor, null);
            if (fields == null) {
                fields = page.fields();
            }
            read.addAll(page.issues());
            progress.read(read.size());
            cursor = page.cursor();
        } while (cursor != null);
        final @Nullable String token = page.changes();
        if (fields == null || token == null) {
            // A whole read's first page names the fields and its last the token.
            throw new IllegalStateException("the board read answered no fields or no token");
        }
        return new Whole(read, fields, new ChangeToken(token));
    }

    private BoardContent wholeBoard(final ForgeAccess access, final Progress progress) {
        final Caches.Key key = key(access);
        final Cache cache = caches.cache(key);
        hardRefresh(access, key, cache, "the board was asked whole", progress);
        final BoardContent answer = cache.board();
        caches.save(key, cache);
        return answer;
    }

    /** {@return the project and credential a call's cache belongs to} */
    private Caches.Key key(final ForgeAccess access) {
        final References.Project project = References.project(board.value());
        return new Caches.Key(access.api(), project.owner(), project.number(), access.token());
    }

    /** Reads the project anew into its cache and writes the cache's file. */
    private void hardRefresh(
            final ForgeAccess access,
            final Caches.Key key,
            final Cache cache,
            final String cause,
            final Progress progress) {
        final IssueCall call = calls.start(access);
        final long started = System.nanoTime();
        // One refresh of a cache at a time; it is reentrant for a poll that finds no cache.
        synchronized (cache.refreshing()) {
            HardRefresh.run(call, pace, References.project(board.value()), cache, progress::read);
            caches.save(key, cache);
        }
        caches.log(
                "github cache: hard refresh of "
                        + board.value()
                        + " in "
                        + (System.nanoTime() - started) / 1_000_000
                        + " ms, because "
                        + cause);
    }

    /** {@return a call's cache, read whole from GitHub first when it holds nothing yet} */
    private Cache loaded(final ForgeAccess access, final Caches.Key key) {
        final Cache cache = caches.cache(key);
        if (!cache.loaded()) {
            hardRefresh(access, key, cache, "no cache was held", Progress.NONE);
        }
        return cache;
    }

    private org.fuin.porelo.issues.api.model.Schema schema(final ForgeAccess access) {
        return loaded(access, key(access)).schema();
    }

    private Changes changedSince(final ForgeAccess access, final ChangeToken since) {
        final Caches.Key key = key(access);
        final Cache cache = caches.cache(key);
        // One refresh of a board at a time, so a poll and a write never read the same change twice.
        synchronized (cache.refreshing()) {
            if (!cache.loaded()) {
                hardRefresh(access, key, cache, "no cache was held", Progress.NONE);
                final Changes whole = cache.changedSince(since);
                caches.save(key, cache);
                return whole;
            }
            final Map<org.fuin.porelo.issues.api.model.ScopeRef, org.fuin.porelo.issues.api.Failure>
                    failed =
                            SoftRefresh.run(
                                    calls.start(access),
                                    pace,
                                    References.project(board.value()),
                                    cache,
                                    sleeper);
            final Changes changes = cache.changedSince(since);
            caches.save(key, cache);
            return new Changes(
                    changes.token(), changes.changed(), changes.gone(), changes.whole(), failed);
        }
    }

    /** Turns an issue as read into the interface's, reading the board's fields only once asked. */
    private ChangedSinceReads.Model model(final ForgeAccess access) {
        // The board's fields are read only when an issue is answered, so a quiet poll asks none,
        // and taken from a whole read's first page where one is read.
        final AtomicReference<IssueModel.@Nullable Board> model = new AtomicReference<>();
        return new ChangedSinceReads.Model() {
            @Override
            public org.fuin.porelo.issues.api.model.Issue of(
                    final TrackerIssue issue, final boolean onBoard) {
                IssueModel.@Nullable Board fields = model.get();
                if (fields == null) {
                    fields = Schemas.board(issues.fields(access, board.value()));
                    model.set(fields);
                }
                return IssueModel.of(issue, onBoard, fields);
            }

            @Override
            public void fields(final List<BoardField> fields) {
                model.compareAndSet(null, Schemas.board(fields));
            }
        };
    }

    /** Looks at the board and its repositories in one request. */
    private ChangedSinceReads.Looker looker(final ForgeAccess access) {
        return new ChangedSinceReads.Looker() {
            @Override
            public String projectId() {
                return issues.fields(access, board.value()).projectId();
            }

            @Override
            public org.fuin.porelo.forge.github.GitHubGraphQl.Look look(
                    final String projectId, final List<String> repositories) {
                final IssueCall call = calls.start(access);
                return pace.read(
                        call,
                        () ->
                                call.projects()
                                        .look(call.token(), projectId, repositories, List.of()));
            }

            @Override
            public Map<String, Map<String, String>> listedVersions() {
                return issues.listedVersions(access, board.value());
            }

            @Override
            public void keepListed(final Map<String, Map<String, String>> generations) {
                issues.keepListed(access, board.value(), generations);
            }
        };
    }

    private org.fuin.porelo.issues.api.view.UnlistedContent unlisted(
            final ForgeAccess access, final Progress progress) {
        return loaded(access, key(access)).unlisted();
    }

    private org.fuin.porelo.issues.api.view.IssueSet named(
            final ForgeAccess access, final View.Issues view, final Progress progress) {
        final org.fuin.porelo.issues.api.view.@Nullable IssueSet cached =
                loaded(access, key(access)).named(view.refs(), view.with());
        if (cached != null) {
            return cached;
        }
        // An issue the cache does not hold, or one an unclear write left, is read from GitHub.
        final IssueCall call = calls.start(access);
        final ProjectFieldsRead look =
                ProjectFieldsRead.read(call, References.project(board.value()), pace);
        return RelatedReads.read(issues, call, look, view, progress);
    }

    private List<Comment> comments(final ForgeAccess access, final View.Comments view) {
        final List<Comment> answer = new ArrayList<>();
        @Nullable String cursor = null;
        do {
            final CommentPage page = issues.issueComments(access, view.issue().value(), cursor);
            for (final TrackerComment comment : page.comments()) {
                final @Nullable String author = comment.author();
                answer.add(
                        new Comment(
                                new CommentRef(comment.id()),
                                null,
                                author == null ? null : new Author(author, Author.Standing.NONE),
                                Instant.parse(comment.created()),
                                comment.body()));
            }
            cursor = page.cursor();
        } while (cursor != null);
        return answer;
    }

    private List<Label> labels(final ForgeAccess access, final View.Labels view) {
        final List<Label> answer = new ArrayList<>();
        for (final IssueLabel label : issues.labels(access, view.scope().value())) {
            answer.add(new Label(label.name(), label.color(), label.description()));
        }
        return answer;
    }
}
