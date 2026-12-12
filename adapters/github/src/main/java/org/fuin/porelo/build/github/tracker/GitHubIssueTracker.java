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
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.issues.BoardIssueReads;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.build.github.issues.CommentReads;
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
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssueTracker;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.TrackerComment;
import org.fuin.porelo.issues.api.TrackerException;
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
 * it. Every view but comments and labels is answered from the project's cache, kept up to date by a
 * quick check and reads of what moved; named issues the cache does not hold are read a hundred a
 * request. Every issue is made by {@link IssueModel}, so its version is the same whichever view
 * read it.
 */
public final class GitHubIssueTracker implements IssueTracker {

    /** How long one call may take before Porelo's limits scale it, as the adapter's own calls. */
    private static final Duration CALL = Duration.ofSeconds(300);

    private final CommentReads texts;

    private final BoardIssueReads named;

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
     * @param calls Makes one call's clients, bound to its deadline.
     * @param pace The adapter process's pace of GitHub's rate limit.
     * @param access Where GitHub is and the token lent for the calls.
     * @param board The project's https address.
     */
    public GitHubIssueTracker(
            final IssueCall.Maker calls,
            final Pace pace,
            final Access access,
            final BoardRef board) {
        this(calls, pace, access, board, Caches.fromEnvironment(System.err::println));
    }

    /**
     * Opens a board on the caches given. Nothing is sent yet.
     *
     * @param calls Makes one call's clients, bound to its deadline.
     * @param pace The adapter process's pace of GitHub's rate limit.
     * @param access Where GitHub is and the token lent for the calls.
     * @param board The project's https address.
     * @param caches The adapter process's caches, one per project and credential.
     */
    public GitHubIssueTracker(
            final IssueCall.Maker calls,
            final Pace pace,
            final Access access,
            final BoardRef board,
            final Caches caches) {
        this(calls, pace, access.api(), access::token, board, caches);
    }

    /**
     * Opens a board in the caller's own process, wired as the adapter wires it: GitHub's REST and
     * GraphQL clients on the HTTP client given, each answer bounded and every request counted, one
     * pace of GitHub's rate limit, and the board's cache kept under {@code files}. Nothing is sent
     * yet.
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
                calls, pace, webBase, token, board, Caches.inFolder(files, System.err::println));
    }

    private GitHubIssueTracker(
            final IssueCall.Maker calls,
            final Pace pace,
            final @Nullable URI api,
            final Supplier<String> token,
            final BoardRef board,
            final Caches caches) {
        this.texts = new CommentReads(pace);
        this.named = new BoardIssueReads(pace);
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
                        case View.Reload reload -> reload(access, progress);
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

    private BoardContent wholeBoard(final ForgeAccess access, final Progress progress) {
        final Caches.Key key = key(access);
        final Cache cache = caches.cache(key);
        synchronized (cache.refreshing()) {
            if (cache.loaded()) {
                // The cache, from this process or from its file after a restart, answers once the
                // quick check and the reads of what moved have brought it up to date.
                final Map<
                                org.fuin.porelo.issues.api.model.ScopeRef,
                                org.fuin.porelo.issues.api.Failure>
                        failed =
                                SoftRefresh.run(
                                        calls.start(access),
                                        pace,
                                        References.project(board.value()),
                                        cache,
                                        sleeper);
                if (!failed.isEmpty()) {
                    // A whole answer has no place for a repository it could not bring up to date:
                    // what was read is kept, and the read fails as a hard refresh would.
                    caches.save(key, cache);
                    throw new org.fuin.porelo.issues.api.TrackerException(
                            failed.values().iterator().next());
                }
            } else {
                hardRefresh(access, key, cache, "no cache was held", progress);
            }
            final BoardContent answer = cache.board();
            caches.save(key, cache);
            return answer;
        }
    }

    /** A person's reload: the cache thrown away and the board read anew. */
    private BoardContent reload(final ForgeAccess access, final Progress progress) {
        final Caches.Key key = key(access);
        final Cache cache = caches.cache(key);
        synchronized (cache.refreshing()) {
            hardRefresh(access, key, cache, "a reload was asked", progress);
            return cache.board();
        }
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
        return RelatedReads.read(named, call, look, view, progress);
    }

    private List<Comment> comments(final ForgeAccess access, final View.Comments view) {
        final List<Comment> answer = new ArrayList<>();
        @Nullable String cursor = null;
        do {
            final CommentPage page =
                    texts.comments(
                            calls.start(access), References.issue(view.issue().value()), cursor);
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
        for (final IssueLabel label :
                texts.labels(calls.start(access), References.repository(view.scope().value()))) {
            answer.add(new Label(label.name(), label.color(), label.description()));
        }
        return answer;
    }
}
