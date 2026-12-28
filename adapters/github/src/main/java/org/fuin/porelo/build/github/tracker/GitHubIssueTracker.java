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
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.issues.BoardIssueReads;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.build.github.issues.CommentReads;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.IssueNames;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.ProjectFieldsRead;
import org.fuin.porelo.build.github.issues.ReadTries;
import org.fuin.porelo.build.github.issues.References;
import org.fuin.porelo.build.github.review.GitHubInstance;
import org.fuin.porelo.build.github.review.GitHubReview;
import org.fuin.porelo.build.http.Transport;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.Strictness;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.HttpObserver;
import org.fuin.porelo.forge.http.Retry;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.IssueTracker;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.TrackerComment;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Comment;
import org.fuin.porelo.issues.api.model.CommentRef;
import org.fuin.porelo.issues.api.model.FetchedAttachment;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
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

    private static final String GITHUB = "https://github.com/";

    private final CommentReads texts;

    private final BoardIssueReads named;

    private final IssueCall.Maker calls;

    private final Pace pace;

    /** The access of each call: where GitHub is and the token lent at that moment. */
    private final Supplier<ForgeAccess> lent;

    private final BoardRef board;

    private final Caches caches;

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
        this(calls, pace, access, board, Caches.fromEnvironment(pace.telemetry()));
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
        final Http unobserved = new Http(http, HttpObserver.NONE);
        final Retry again = ReadTries.of(LimitFactors.DEFAULT, Telemetry.off());
        final GitHub rest =
                new GitHubClient(apiBase, webBase, unobserved, Strictness.LENIENT)
                        .withListener(CallMeter::heard)
                        .withRetry(again)
                        .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
        final GitHubProjects projects =
                new GitHubGraphQl(apiBase, unobserved, Strictness.LENIENT)
                        .withListener(CallMeter::heard)
                        .withRetry(again)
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
        return api == null ? GITHUB : api.toString();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <R> R read(final View<R> view, final Progress progress) {
        final Instant until = calls.clock().instant().plus(calls.length());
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
                        case View.WholeBoard whole ->
                                named(access).out(wholeBoard(access, until, progress));
                        case View.Reload reload ->
                                named(access).out(reload(access, until, progress));
                        case View.Unlisted unlisted ->
                                named(access).out(unlisted(access, progress));
                        case View.Issues named -> byName(access, until, named, progress);
                        case View.ChangedSince changed ->
                                named(access).out(changedSince(access, until, changed.since()));
                        case View.Comments comments -> comments(access, until, comments);
                        case View.Labels labels -> labels(access, until, labels);
                    };
        } catch (final RuntimeException e) {
            throw Failures.of(e, about, access.token());
        } catch (final OutOfMemoryError e) {
            tellMemoryShort("github read: the adapter's memory ran short");
            throw new TrackerException(
                    new Failure.Internal("The adapter's memory ran short in the read"));
        }
    }

    @Override
    public URI attach(
            final IssueRef issue, final Path file, final String name, final String contentType) {
        return transfer(
                issue,
                (access, call) ->
                        new Attachments(call, pace).attach(known(issue), file, name, contentType));
    }

    @Override
    public FetchedAttachment fetch(final IssueRef issue, final URI address, final Path into) {
        return transfer(
                issue,
                (access, call) -> {
                    final IssueRef full = known(issue);
                    final Cache cache = caches.cache(key(access));
                    return new Attachments(call, pace)
                            .fetch(
                                    full,
                                    address,
                                    into,
                                    issue.value(),
                                    link ->
                                            cache.links(
                                                    new IssueRef(cache.asHeld(full.value())),
                                                    link));
                });
    }

    /** Runs a transfer beside the board's refreshes and writes, never in their turn. */
    private <T> T transfer(
            final IssueRef issue, final BiFunction<ForgeAccess, IssueCall, T> transfer) {
        final Instant until = calls.clock().instant().plus(calls.length());
        final ForgeAccess access = lent.get();
        try {
            if (!takesAttachments(access)) {
                throw new FunctionNotSupported(ATTACHMENTS);
            }
            return transfer.apply(access, started(access, until));
        } catch (final FunctionNotSupported e) {
            throw e;
        } catch (final RuntimeException e) {
            throw Failures.of(e, issue.value(), access.token());
        }
    }

    /** Whether the instance is github.com, the only one whose attachments were measured. */
    private static boolean takesAttachments(final ForgeAccess access) {
        try {
            return GITHUB.equals(GitHubInstance.webRoot(access.api()));
        } catch (final GitHubReview.InvalidArgument e) {
            throw new IllegalArgumentException("api is no GitHub instance's address", e);
        }
    }

    @Override
    public List<BatchResult> execute(final List<Batch> batches, final Duration within) {
        final Instant until = calls.clock().instant().plus(within);
        final WriteLine line = new WriteLine(batches);
        final ForgeAccess access = lent.get();
        final Caches.Key key = key(access);
        final Cache cache = caches.cache(key);
        line.waiting();
        // One refresh or write of a board at a time, so each checks against the board as it is.
        synchronized (cache.refreshing()) {
            line.held();
            try {
                return write(access, key, cache, batches, until, line);
            } finally {
                caches.save(key, cache);
                final String ended = line.end();
                caches.log(
                        "github write: " + WriteLine.address(board) + ", " + ended,
                        "github write: " + ended);
            }
        }
    }

    /** Brings the cache up to date, then writes the batches on it. */
    private List<BatchResult> write(
            final ForgeAccess access,
            final Caches.Key key,
            final Cache cache,
            final List<Batch> given,
            final Instant until,
            final WriteLine line) {
        final IssueCall call;
        final ProjectFieldsRead fields;
        final BoardNames called;
        final List<BoardNames.Entered> entered = new ArrayList<>();
        final List<Batch> batches;
        try {
            call = started(access, until);
            line.counted(call.meter());
            final References.Project project = References.project(board.value());
            if (!cache.loaded()) {
                // Only a whole read fills the cache; the caller reads the board whole and sends
                // again.
                throw notLoaded();
            }
            // The quick check, then what moved: expectations are checked on the board as it is.
            SoftRefresh.run(call, pace, project, cache);
            called = named(access);
            for (final Batch each : given) {
                entered.add(called.entered(each));
            }
            batches =
                    entered.stream()
                            .map(BoardNames.Entered::batch)
                            .filter(java.util.Objects::nonNull)
                            .toList();
            final ProjectFieldsRead held = cache.fieldsRead();
            // A field or option the cache does not name is looked for on GitHub before refusing.
            fields =
                    Executor.holds(held, cache.issueFields(), batches)
                            ? held
                            : ProjectFieldsRead.read(call, project, pace);
        } catch (final RuntimeException e) {
            // Nothing was written yet: every batch is told why, none is guessed at.
            return notWritten(given, Failures.of(e, board.value(), access.token()).failure());
        } catch (final OutOfMemoryError e) {
            cache.forget();
            tellMemoryShort("github write: the adapter's memory ran short before it, nothing sent");
            return notWritten(
                    given,
                    new Failure.Internal(
                            "The adapter's memory ran short before it wrote; nothing was sent"));
        } finally {
            line.looked();
        }
        try {
            final java.util.Iterator<BatchResult> written =
                    (batches.isEmpty()
                                    ? List.<BatchResult>of()
                                    : Executor.execute(
                                            call,
                                            pace,
                                            cache,
                                            References.project(board.value()).owner(),
                                            fields,
                                            batches))
                            .iterator();
            final List<BatchResult> answer = new ArrayList<>();
            for (final BoardNames.Entered each : entered) {
                final @Nullable BatchResult refused = each.refused();
                answer.add(refused != null ? refused : called.out(written.next()));
            }
            return answer;
        } catch (final RuntimeException e) {
            // A failure of the adapter's own after the first write: what was sent may stand, so
            // every command is answered unknown and every issue named is read again.
            Executor.named(batches).forEach(ref -> cache.markReadAgainByReference(ref.value()));
            final String own =
                    "github write: the batches failed in the adapter, every command unknown: "
                            + e.getClass().getName();
            final String where =
                    " at " + (e.getStackTrace().length == 0 ? "?" : e.getStackTrace()[0]);
            pace.lines()
                    .line(
                            (own + ": " + e.getMessage() + where)
                                    .replace(access.token(), "<token>"),
                            own + where);
            return unanswered(
                    entered, new Failure.Internal("The adapter failed after it began to write"));
        } catch (final OutOfMemoryError e) {
            // As above: what was sent may stand, and the board is read anew.
            cache.forget();
            tellMemoryShort(
                    "github write: the adapter's memory ran short in it, every command unknown");
            return unanswered(
                    entered,
                    new Failure.Internal(
                            "The adapter's memory ran short in the write; what was sent is not known"));
        } finally {
            line.wrote();
        }
    }

    /** Every batch answered as not written, for one cause. */
    private static List<BatchResult> notWritten(final List<Batch> batches, final Failure why) {
        final List<BatchResult> none = new ArrayList<>();
        for (final Batch batch : batches) {
            none.add(new BatchResult.NotWritten(batch.id(), null, why));
        }
        return none;
    }

    /** Every batch that was sent answered as unknown, one refused before keeps its refusal. */
    private static List<BatchResult> unanswered(
            final List<BoardNames.Entered> entered, final Failure why) {
        final List<BatchResult> answer = new ArrayList<>();
        for (final BoardNames.Entered each : entered) {
            final @Nullable BatchResult refused = each.refused();
            final @Nullable Batch batch = each.batch();
            answer.addAll(
                    refused != null
                            ? List.of(refused)
                            : unknown(List.of(java.util.Objects.requireNonNull(batch)), why));
        }
        return answer;
    }

    /** Every command of every batch answered as unknown, for one cause. */
    private static List<BatchResult> unknown(final List<Batch> batches, final Failure why) {
        final List<BatchResult> unknown = new ArrayList<>();
        for (final Batch batch : batches) {
            unknown.add(
                    new BatchResult.Written(
                            batch.id(),
                            batch.commands().stream()
                                    .<CommandResult>map(
                                            command -> new CommandResult.Unknown(command.id(), why))
                                    .toList(),
                            Map.of(),
                            Map.of(),
                            List.of()));
        }
        return unknown;
    }

    /**
     * Runs a read that changes a cache, one refresh of a board at a time, and empties the cache
     * when memory runs short in it.
     */
    private static <T> T refreshing(final Cache cache, final Supplier<T> work) {
        synchronized (cache.refreshing()) {
            try {
                return work.get();
            } catch (final OutOfMemoryError e) {
                cache.forget();
                throw e;
            }
        }
    }

    private void tellMemoryShort(final String said) {
        pace.lines().line(said, said);
    }

    private BoardContent wholeBoard(
            final ForgeAccess access, final Instant until, final Progress progress) {
        final Caches.Key key = key(access);
        final Cache cache = caches.cache(key);
        return refreshing(
                cache,
                () -> {
                    // The cache, from this process or from its file after a restart, is the source:
                    // it
                    // answers alone, and GitHub is asked only by a poll's soft refresh or before a
                    // write.
                    if (!cache.loaded()) {
                        hardRefresh(
                                started(access, until), key, cache, Refresh.HARD_EMPTY, progress);
                    }
                    // The answer's token is a cache time handed out, kept in the file for a
                    // restart.
                    final BoardContent answer = cache.board();
                    caches.save(key, cache);
                    return answer;
                });
    }

    /** A person's reload: the cache thrown away and the board read anew. */
    private BoardContent reload(
            final ForgeAccess access, final Instant until, final Progress progress) {
        final Caches.Key key = key(access);
        final Cache cache = caches.cache(key);
        return refreshing(
                cache,
                () -> {
                    hardRefresh(started(access, until), key, cache, Refresh.HARD_RELOAD, progress);
                    final BoardContent answer = cache.board();
                    // The answer's token is the latest time handed out, which the file keeps too.
                    caches.save(key, cache);
                    return answer;
                });
    }

    /**
     * Starts a call that ends at the moment given, counted from its arrival, so one that waited for
     * another call of the board has only what is left.
     *
     * @throws TrackerException When that moment has passed: its caller waits no more, and nothing
     *     is asked or written for it.
     */
    private IssueCall started(final ForgeAccess access, final Instant until) {
        final Duration left = Duration.between(calls.clock().instant(), until);
        if (!left.isPositive()) {
            throw new TrackerException(
                    new Failure.Unreachable(
                            "The call's time passed while it waited for another call of "
                                    + board.value()
                                    + "; nothing was sent"));
        }
        return calls.start(access, left);
    }

    /** The names people of the board use; GitHub's full names are used everywhere inside. */
    private IssueNames names() {
        return new IssueNames(References.project(board.value()).owner());
    }

    /** {@return the edge every name of a call that rests on the cache goes through} */
    private BoardNames named(final ForgeAccess access) {
        return new BoardNames(names(), caches.cache(key(access)));
    }

    /**
     * Returns GitHub's full name of the one issue a call is about.
     *
     * @throws ForgeIssuesRefused NoSuchIssue when no issue has that name.
     */
    private IssueRef known(final IssueRef ref) {
        final @Nullable String full = names().full(ref.value());
        if (full == null) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        }
        return new IssueRef(full);
    }

    /** {@return the project and credential a call's cache belongs to} */
    private Caches.Key key(final ForgeAccess access) {
        final References.Project project = References.project(board.value());
        return new Caches.Key(access.api(), project.owner(), project.number(), access.token());
    }

    /** Reads the project anew into its cache and writes the cache's file. */
    private void hardRefresh(
            final IssueCall call,
            final Caches.Key key,
            final Cache cache,
            final Refresh refresh,
            final Progress progress) {
        final long began = System.nanoTime();
        // One refresh of a cache at a time; it is reentrant for a poll that finds no cache.
        synchronized (cache.refreshing()) {
            final References.Project project = References.project(board.value());
            refresh.recorded(
                    call,
                    pace,
                    project,
                    cache,
                    () -> {
                        final long at = HardRefresh.run(call, pace, project, cache, progress::read);
                        caches.save(key, cache);
                        return at;
                    });
        }
        final String took =
                " in "
                        + (System.nanoTime() - began) / 1_000_000
                        + " ms, because "
                        + (refresh == Refresh.HARD_EMPTY
                                ? "no cache was held"
                                : "a reload was asked");
        caches.log(
                "github cache: hard refresh of " + WriteLine.address(board) + took,
                "github cache: hard refresh of a board" + took);
    }

    /**
     * {@return a call's cache; refused as not loaded when it holds nothing yet, since only a whole
     * read (WholeBoard or Reload) fills it}
     */
    private Cache loaded(final Caches.Key key) {
        final Cache cache = caches.cache(key);
        if (!cache.loaded()) {
            throw notLoaded();
        }
        return cache;
    }

    /** {@return the refusal of a call that needs the cache while it holds nothing} */
    private TrackerException notLoaded() {
        return new TrackerException(
                new Failure.NotLoaded(
                        "The GitHub adapter holds no copy of "
                                + board.value()
                                + " yet: read the board whole first"));
    }

    private org.fuin.porelo.issues.api.model.Schema schema(final ForgeAccess access) {
        return loaded(key(access)).schema(takesAttachments(access));
    }

    private Changes changedSince(
            final ForgeAccess access, final Instant until, final ChangeToken since) {
        final Caches.Key key = key(access);
        final Cache cache = caches.cache(key);
        // One refresh of a board at a time, so a poll and a write never read the same change twice.
        return refreshing(
                cache,
                () -> {
                    if (!cache.loaded()) {
                        // A poll never reads the whole board: the caller does, by WholeBoard.
                        throw notLoaded();
                    }
                    final Map<
                                    org.fuin.porelo.issues.api.model.ScopeRef,
                                    org.fuin.porelo.issues.api.Failure>
                            failed =
                                    SoftRefresh.run(
                                            started(access, until),
                                            pace,
                                            References.project(board.value()),
                                            cache);
                    final Changes changes = cache.changedSince(since);
                    caches.save(key, cache);
                    return new Changes(
                            changes.token(),
                            changes.changed(),
                            changes.gone(),
                            changes.whole(),
                            failed);
                });
    }

    private org.fuin.porelo.issues.api.view.UnlistedContent unlisted(
            final ForgeAccess access, final Progress progress) {
        return loaded(key(access)).unlisted();
    }

    /** Reads the issues named; a name of another form is missing, and GitHub is not asked. */
    private org.fuin.porelo.issues.api.view.IssueSet byName(
            final ForgeAccess access,
            final Instant until,
            final View.Issues view,
            final Progress progress) {
        loaded(key(access));
        final BoardNames called = named(access);
        final List<IssueRef> known = new ArrayList<>();
        final List<IssueRef> missing = new ArrayList<>();
        for (final IssueRef ref : view.refs()) {
            final @Nullable IssueRef full = called.full(ref);
            if (full == null) {
                missing.add(ref);
            } else {
                known.add(full);
            }
        }
        return called.out(
                known.isEmpty()
                        ? new org.fuin.porelo.issues.api.view.IssueSet(Map.of(), List.of())
                        : named(access, until, new View.Issues(known, view.with()), progress),
                missing);
    }

    private org.fuin.porelo.issues.api.view.IssueSet named(
            final ForgeAccess access,
            final Instant until,
            final View.Issues view,
            final Progress progress) {
        final Cache cache = loaded(key(access));
        final org.fuin.porelo.issues.api.view.@Nullable IssueSet cached =
                cache.named(view.refs(), view.with());
        if (cached != null) {
            return toldArchived(access, until, cache, view.refs(), cached);
        }
        // An issue the cache does not hold, or one an unclear write left, is read from GitHub.
        final IssueCall call = started(access, until);
        final ProjectFieldsRead look =
                ProjectFieldsRead.read(call, References.project(board.value()), pace);
        return RelatedReads.read(
                named, call, look, view, progress, loaded(key(access))::linksAsHeld);
    }

    /**
     * Tells of each named issue answered off the board whether GitHub holds an archived item of it:
     * only GitHub knows, since its list of items leaves an archived and a removed one out alike.
     */
    private org.fuin.porelo.issues.api.view.IssueSet toldArchived(
            final ForgeAccess access,
            final Instant until,
            final Cache cache,
            final List<IssueRef> refs,
            final org.fuin.porelo.issues.api.view.IssueSet cached) {
        final Map<String, IssueRef> without =
                cache.byId(refs.stream().filter(ref -> offBoard(cached, ref)).toList());
        if (without.isEmpty()) {
            return cached;
        }
        final java.util.Set<String> archived =
                named.archived(
                        started(access, until), cache.projectId(), List.copyOf(without.keySet()));
        final Map<IssueRef, org.fuin.porelo.issues.api.model.Issue> issues =
                new java.util.LinkedHashMap<>(cached.issues());
        without.forEach(
                (id, ref) ->
                        issues.computeIfPresent(
                                ref,
                                (same, issue) ->
                                        IssueModel.archived(issue, archived.contains(id))));
        return new org.fuin.porelo.issues.api.view.IssueSet(issues, cached.missing());
    }

    private static boolean offBoard(
            final org.fuin.porelo.issues.api.view.IssueSet answered, final IssueRef ref) {
        return answered.issue(ref).filter(issue -> !issue.onBoard()).isPresent();
    }

    private List<Comment> comments(
            final ForgeAccess access, final Instant until, final View.Comments view) {
        // One call for every page, so the whole read ends by its one limit.
        final References.Issue issue = References.issue(known(view.issue()).value());
        final IssueCall call = started(access, until);
        final List<Comment> answer = new ArrayList<>();
        @Nullable String cursor = null;
        do {
            final CommentPage page = texts.comments(call, issue, cursor);
            for (final TrackerComment comment : page.comments()) {
                final @Nullable String url = comment.url();
                answer.add(
                        new Comment(
                                new CommentRef(comment.id()),
                                url == null ? null : URI.create(url),
                                IssueModel.author(comment.author(), comment.authorStanding()),
                                Instant.parse(comment.created()),
                                comment.body()));
            }
            cursor = page.cursor();
        } while (cursor != null);
        return answer;
    }

    private List<Label> labels(
            final ForgeAccess access, final Instant until, final View.Labels view) {
        final List<Label> answer = new ArrayList<>();
        for (final IssueLabel label :
                texts.labels(started(access, until), References.repository(view.scope().value()))) {
            answer.add(new Label(label.name(), label.color(), label.description()));
        }
        return answer;
    }
}
