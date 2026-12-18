package org.fuin.porelo.issues.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ExtraService;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Comment;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.IssueSet;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.fuin.porelo.wire.varlink.VarlinkServer.Replies;
import org.jspecify.annotations.Nullable;

/**
 * The commands-and-views issues service, {@code org.fuin.porelo.Issues1}, as an adapter built on
 * porelo-build-api serves it beside Porelo's own: given to {@code BuildMain.run} or {@code
 * BuildServer}, it holds the describe to {@link IssuesContract#ISSUES} and answers the methods from
 * the tracker its source opens for each call, since the board and the token come with every call
 * and the adapter keeps neither.
 *
 * <p>A read is answered with varlink {@code more}: each reply holds under 1 MiB of JSON, {@code
 * continues} says whether another follows, {@code read} counts the issues sent so far and {@code
 * token} comes with the last reply alone. A call that did not ask for {@code more} is answered in
 * one reply. A {@link TrackerException} answers the interface's error of its failure's case, with
 * the lent token taken out of every text. A batch is answered with its results always; what an
 * adapter that fails is not, since nothing says what was written, answers {@code Internal}.
 *
 * <p>While the tracker works on a call asked with {@code more}, a reply of nothing new goes out at
 * least every {@link #BEAT}, which the interface allows: an empty page with {@code continues} true
 * and the count unchanged. A caller's wait for one reply therefore holds for a read or batch of any
 * length, as long as it is at least twice that.
 */
public final class IssuesService implements ExtraService {

    private static final String IFACE = IssuesContract.ISSUES.varlinkInterface();

    /** The room a reply leaves for its envelope and for the members that are no list entries. */
    private static final int HEADROOM = 64 * 1024;

    /** What the entries of one reply may add up to. */
    static final int REPLY_BUDGET = IssuesProtocol.MAX_TEXT_BYTES - HEADROOM;

    /** How long the tracker may work before a reply of nothing new goes out. */
    static final Duration BEAT = Duration.ofSeconds(10);

    /** What a failure's message in a result is cut to when the result would not fit a reply. */
    static final int CUT_MESSAGE = 200;

    private final BiFunction<Access, BoardRef, IssueTracker> trackers;

    private final Duration beat;

    /**
     * Serves the trackers a source opens.
     *
     * @param trackers opens the tracker of one board for the access one call lends; nothing is sent
     *     to the tracker yet
     */
    public IssuesService(final BiFunction<Access, BoardRef, IssueTracker> trackers) {
        this(trackers, BEAT);
    }

    /**
     * Serves the trackers a source opens, beating at the given pace.
     *
     * @param trackers opens the tracker of one board for the access one call lends
     * @param beat how long the tracker may work before a reply of nothing new goes out
     */
    IssuesService(final BiFunction<Access, BoardRef, IssueTracker> trackers, final Duration beat) {
        this.trackers = Objects.requireNonNull(trackers, "trackers");
        this.beat = Objects.requireNonNull(beat, "beat");
    }

    /**
     * Serves the trackers an {@link IssueTrackers} opens.
     *
     * @param trackers the kind of tracker this adapter is for
     * @return the service
     */
    public static IssuesService of(final IssueTrackers trackers) {
        Objects.requireNonNull(trackers, "trackers");
        return new IssuesService(trackers::open);
    }

    /**
     * Returns the issues contract.
     *
     * @return {@link IssuesContract#ISSUES}
     */
    @Override
    public ServiceContract contract() {
        return IssuesContract.ISSUES;
    }

    /**
     * Returns the IDL of {@code org.fuin.porelo.Issues1}, as this jar carries it.
     *
     * @return the IDL text
     */
    @Override
    public String idl() {
        return IssuesContract.idl();
    }

    /**
     * Registers the methods of {@code org.fuin.porelo.Issues1}, each answering {@code NotSupported}
     * for a function the describe leaves out.
     *
     * @param server the adapter's server
     * @param description the adapter's checked describe
     */
    @Override
    public void register(final VarlinkServer server, final AdapterDescription description) {
        server.serving(IFACE, IssuesContract.idl());
        serve(server, description, "Schema", "read", this::schema);
        serve(server, description, "WholeBoard", "read", this::wholeBoard);
        serve(server, description, "Reload", "read", this::reload);
        serve(server, description, "Issues", "read", this::issues);
        serve(server, description, "ChangedSince", "read", this::changedSince);
        serve(server, description, "Unlisted", "unlisted", this::unlisted);
        serve(server, description, "Comments", "comments", this::comments);
        serve(server, description, "Labels", "labels", this::labels);
        serve(server, description, "Execute", "execute", this::execute);
    }

    /**
     * What answers one method: given the board's tracker, the call's parameters and the replies.
     */
    @FunctionalInterface
    private interface Handler {
        void answer(Supplier<IssueTracker> tracker, Map<String, Object> parameters, Replies replies)
                throws IOException;
    }

    private void serve(
            final VarlinkServer server,
            final AdapterDescription description,
            final String method,
            final String function,
            final Handler handler) {
        server.method(
                IFACE,
                method,
                Allowed.OWNER,
                (caller, parameters, replies) -> {
                    if (!description.serves(IssuesContract.ISSUES.name(), function)) {
                        throw new VarlinkException(
                                IssuesContract.ISSUES.method(FunctionNotSupported.ERROR),
                                Map.of("function", function));
                    }
                    final Access access =
                            shaped("access", () -> IssuesWire.access(parameters.get("access")));
                    final BoardRef board =
                            shaped("board", () -> IssuesWire.board(parameters.get("board")));
                    try {
                        handler.answer(() -> trackers.apply(access, board), parameters, replies);
                    } catch (VarlinkException | IOException passed) {
                        throw passed;
                    } catch (UncheckedIOException ex) {
                        throw ex.getCause();
                    } catch (TrackerException ex) {
                        throw error(IssuesWire.scrubbed(ex.failure(), access.token()));
                    } catch (RuntimeException ex) {
                        final StackTraceElement[] at = ex.getStackTrace();
                        told(
                                method
                                        + " failed in the adapter: "
                                        + ex.getClass().getName()
                                        + ": "
                                        + ex.getMessage()
                                        + (at.length > 0 ? " at " + at[0] : ""),
                                access.token());
                        throw error(new Failure.Internal(said(ex, access.token())));
                    }
                });
    }

    // ---------------------------------------------------------------- the reads

    private void schema(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        replies.last(
                Map.of("schema", IssuesWire.schema(tracker.get().read(new View.BoardSchema()))));
    }

    private void wholeBoard(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        board(tracker, replies, new View.WholeBoard());
    }

    private void reload(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        board(tracker, replies, new View.Reload());
    }

    /** Answers the whole board a view reads, in pages. */
    private void board(
            final Supplier<IssueTracker> tracker,
            final Replies replies,
            final View<BoardContent> view)
            throws IOException {
        final Pager pager = new Pager(replies, List.of("issues"), "issues", Map.of());
        final BoardContent content = working(pager, () -> tracker.get().read(view));
        for (final Issue each : content.issues()) {
            wired(pager, "issues", each);
        }
        pager.last(Map.of("token", changeToken(content.token().value())));
    }

    private void unlisted(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final Pager pager =
                new Pager(replies, List.of("issues"), "issues", Map.of("failed", Map.of()));
        final UnlistedContent content =
                working(pager, () -> tracker.get().read(new View.Unlisted()));
        for (final Issue each : content.issues()) {
            pager.add("issues", IssuesWire.issue(each));
        }
        pager.last(Map.of("failed", failed(content.failed(), token(parameters))));
    }

    private void issues(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final List<IssueRef> refs = shaped("refs", () -> IssuesWire.references(parameters, "refs"));
        final var related = shaped("related", () -> IssuesWire.related(parameters));
        final Pager pager = new Pager(replies, List.of("issues", "missing"), "issues", Map.of());
        final IssueSet set =
                working(pager, () -> tracker.get().read(new View.Issues(refs, related)));
        // The asked ones in the order asked, then what else came with them, in a fixed order.
        final Set<IssueRef> sent = new HashSet<>();
        for (final IssueRef ask : refs) {
            final @Nullable Issue issue = set.issues().get(ask);
            if (issue != null && sent.add(ask)) {
                pager.add("issues", IssuesWire.asked(ask, issue));
            }
        }
        final List<Map.Entry<IssueRef, Issue>> others = new ArrayList<>();
        for (final Map.Entry<IssueRef, Issue> entry : set.issues().entrySet()) {
            if (!sent.contains(entry.getKey())) {
                others.add(entry);
            }
        }
        others.sort(java.util.Comparator.comparing(entry -> entry.getKey().value()));
        for (final Map.Entry<IssueRef, Issue> entry : others) {
            pager.add("issues", IssuesWire.asked(entry.getKey(), entry.getValue()));
        }
        for (final IssueRef each : set.missing()) {
            pager.add("missing", each.value());
        }
        pager.last(Map.of());
    }

    private void changedSince(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final @Nullable ChangeToken since =
                shaped("since", () -> optionalToken(parameters, "since"));
        if (since == null) {
            throw Parameters.invalid("since");
        }
        final Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("whole", Boolean.FALSE);
        defaults.put("failed", Map.of());
        final Pager pager = new Pager(replies, List.of("changed", "gone"), "changed", defaults);
        final Changes changes =
                working(pager, () -> tracker.get().read(new View.ChangedSince(since)));
        for (final Issue each : changes.changed()) {
            wired(pager, "changed", each);
        }
        for (final IssueRef each : changes.gone()) {
            pager.add("gone", each.value());
        }
        final Map<String, Object> last = new LinkedHashMap<>();
        last.put("whole", Boolean.valueOf(changes.whole()));
        last.put("failed", failed(changes.failed(), token(parameters)));
        last.put("token", changeToken(changes.token().value()));
        pager.last(last);
    }

    private void comments(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final IssueRef issue =
                shaped("issue", () -> IssuesWire.issueRef(required(parameters, "issue")));
        final Pager pager = new Pager(replies, List.of("comments"), null, Map.of());
        final List<Comment> comments =
                working(pager, () -> tracker.get().read(new View.Comments(issue)));
        for (final Comment each : comments) {
            pager.add("comments", IssuesWire.comment(each));
        }
        pager.last(Map.of());
    }

    private void labels(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final ScopeRef scope =
                shaped(
                        "scope",
                        () ->
                                new ScopeRef(
                                        IssuesWire.string(required(parameters, "scope"), "scope")));
        final List<Label> labels = tracker.get().read(new View.Labels(scope));
        final List<Object> answer = new ArrayList<>();
        for (final Label each : labels) {
            answer.add(IssuesWire.label(each));
        }
        replies.last(Map.of("labels", answer));
    }

    // ---------------------------------------------------------------- the write

    private void execute(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final List<Batch> batches =
                shaped("batches", () -> IssuesWire.each(parameters, "batches", IssuesWire::batch));
        final Duration within = shaped("withinMillis", () -> IssuesWire.within(parameters));
        final Pager pager = new Pager(replies, List.of("results"), null, Map.of());
        final List<BatchResult> results =
                working(pager, () -> tracker.get().execute(batches, within));
        if (results.size() != batches.size()) {
            told(
                    "Execute: the tracker answered "
                            + results.size()
                            + " result(s) for "
                            + batches.size()
                            + " batch(es)",
                    token(parameters));
            throw error(
                    new Failure.Internal(
                            "The tracker answered another number of results than batches"));
        }
        for (int at = 0; at < results.size(); at++) {
            if (!results.get(at).batch().equals(batches.get(at).id())) {
                told(
                        "Execute: the tracker answered batch "
                                + results.get(at).batch().value()
                                + " in the place of "
                                + batches.get(at).id().value(),
                        token(parameters));
                throw error(
                        new Failure.Internal(
                                "The tracker answered the results in another order than the batches"));
            }
        }
        for (final BatchResult each : results) {
            pager.add("results", fitting(scrubbed(each, token(parameters))));
        }
        pager.last(Map.of());
    }

    /**
     * A result as one reply holds it: one whose issues as they stand after the write would take it
     * past the reply's budget is sent without them, which the interface allows; the caller reads
     * them by name.
     */
    private static Map<String, Object> fitting(final BatchResult result) {
        final Map<String, Object> wire = IssuesWire.batchResult(result);
        if (fits(wire)) {
            return wire;
        }
        final BatchResult bare =
                switch (result) {
                    case BatchResult.Written written ->
                            new BatchResult.Written(
                                    written.batch(),
                                    written.commands(),
                                    written.created(),
                                    written.comments(),
                                    List.of());
                    case BatchResult.Conflict conflict ->
                            new BatchResult.Conflict(
                                    conflict.batch(), conflict.changed(), List.of());
                    case BatchResult.NotWritten not -> not;
                };
        final Map<String, Object> without = IssuesWire.batchResult(bare);
        if (fits(without)) {
            return without;
        }
        final Map<String, Object> cut = IssuesWire.batchResult(cut(bare));
        if (fits(cut)) {
            return cut;
        }
        // Even its commands' words do not fit: what each did is no longer sent, so each is
        // unknown, and the caller reads before it writes again rather than losing the batch.
        System.err.println(
                "issues Execute: the result of batch "
                        + result.batch().value()
                        + " took "
                        + Json.write(cut).getBytes(StandardCharsets.UTF_8).length
                        + " bytes even cut, past a reply's "
                        + REPLY_BUDGET
                        + ": every command answered unknown");
        return IssuesWire.batchResult(unknown(bare));
    }

    private static boolean fits(final Map<String, Object> wire) {
        return Json.write(wire).getBytes(StandardCharsets.UTF_8).length < REPLY_BUDGET;
    }

    /** A result whose failures say at most {@link #CUT_MESSAGE} characters each. */
    private static BatchResult cut(final BatchResult result) {
        return switch (result) {
            case BatchResult.Written written -> {
                final List<CommandResult> commands = new ArrayList<>();
                for (final CommandResult each : written.commands()) {
                    commands.add(
                            switch (each) {
                                case CommandResult.Partly partly ->
                                        new CommandResult.Partly(
                                                partly.command(), cut(partly.why()));
                                case CommandResult.Failed failed ->
                                        new CommandResult.Failed(
                                                failed.command(), cut(failed.why()));
                                case CommandResult.Unknown unknown ->
                                        new CommandResult.Unknown(
                                                unknown.command(),
                                                cut(unknown.why()),
                                                unknown.lookedUp(),
                                                unknown.matches());
                                default -> each;
                            });
                }
                yield new BatchResult.Written(
                        written.batch(),
                        commands,
                        written.created(),
                        written.comments(),
                        written.issues());
            }
            case BatchResult.NotWritten not ->
                    new BatchResult.NotWritten(not.batch(), not.command(), cut(not.why()));
            case BatchResult.Conflict conflict -> conflict;
        };
    }

    private static Failure cut(final Failure failure) {
        final String message = failure.message();
        if (message.length() <= CUT_MESSAGE) {
            return failure;
        }
        final String shorter = message.substring(0, CUT_MESSAGE);
        return switch (failure) {
            case Failure.RateLimited limited ->
                    new Failure.RateLimited(limited.retryAfter(), shorter);
            case Failure.CredentialRefused refused -> new Failure.CredentialRefused(shorter);
            case Failure.NotFound missing -> new Failure.NotFound(missing.what(), shorter);
            case Failure.NotSupported unsupported ->
                    new Failure.NotSupported(unsupported.capability(), shorter);
            case Failure.Invalid invalid -> new Failure.Invalid(invalid.part(), shorter);
            case Failure.Refused refused -> new Failure.Refused(refused.part(), shorter);
            case Failure.Unreachable unreachable -> new Failure.Unreachable(shorter);
            case Failure.NotLoaded notLoaded -> new Failure.NotLoaded(shorter);
            case Failure.Internal internal -> new Failure.Internal(shorter);
        };
    }

    /** A written result with every command unknown and nothing of what it made. */
    private static BatchResult unknown(final BatchResult result) {
        if (!(result instanceof BatchResult.Written written)) {
            return result;
        }
        final List<CommandResult> commands = new ArrayList<>();
        for (final CommandResult each : written.commands()) {
            commands.add(
                    new CommandResult.Unknown(
                            each.command(),
                            new Failure.Internal("The batch's result was too large to send")));
        }
        return new BatchResult.Written(written.batch(), commands, Map.of(), Map.of(), List.of());
    }

    /** The failed scopes of a read as the wire holds them, without the lent token. */
    private static Map<String, Object> failed(
            final Map<ScopeRef, Failure> failed, final String token) {
        final Map<ScopeRef, Failure> scrubbed = new LinkedHashMap<>();
        for (final Map.Entry<ScopeRef, Failure> each : failed.entrySet()) {
            scrubbed.put(each.getKey(), IssuesWire.scrubbed(each.getValue(), token));
        }
        return IssuesWire.failed(scrubbed);
    }

    /**
     * Runs the tracker's work, sending a reply of nothing new at least every {@link #beat} while it
     * works, so the caller's wait for one reply holds for work of any length.
     */
    private <T> T working(final Pager pager, final Supplier<T> work) {
        if (!pager.streaming()) {
            return work.get();
        }
        final CompletableFuture<T> done = new CompletableFuture<>();
        final Thread worker =
                Thread.ofVirtual()
                        .name("issues-tracker-work")
                        .start(
                                () -> {
                                    try {
                                        done.complete(work.get());
                                    } catch (Throwable failed) {
                                        done.completeExceptionally(failed);
                                    }
                                });
        try {
            while (true) {
                try {
                    return done.get(beat.toNanos(), TimeUnit.NANOSECONDS);
                } catch (TimeoutException stillWorking) {
                    pager.beat();
                }
            }
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof RuntimeException failed) {
                throw failed;
            }
            if (ex.getCause() instanceof Error failed) {
                throw failed;
            }
            throw new IllegalStateException("The tracker failed", ex.getCause());
        } catch (InterruptedException ex) {
            worker.interrupt();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The call was interrupted while the tracker worked");
        }
    }

    /** The token lent for the call, as its access names it. */
    private static String token(final Map<String, Object> parameters) {
        return IssuesWire.access(parameters.get("access")).token();
    }

    /** A result without the lent token in any failure it carries. */
    private static BatchResult scrubbed(final BatchResult result, final String token) {
        return switch (result) {
            case BatchResult.Written written -> {
                final List<CommandResult> commands = new ArrayList<>();
                for (final CommandResult each : written.commands()) {
                    commands.add(
                            switch (each) {
                                case CommandResult.Partly partly ->
                                        new CommandResult.Partly(
                                                partly.command(),
                                                IssuesWire.scrubbed(partly.why(), token));
                                case CommandResult.Failed failed ->
                                        new CommandResult.Failed(
                                                failed.command(),
                                                IssuesWire.scrubbed(failed.why(), token));
                                case CommandResult.Unknown unknown ->
                                        new CommandResult.Unknown(
                                                unknown.command(),
                                                IssuesWire.scrubbed(unknown.why(), token),
                                                unknown.lookedUp(),
                                                unknown.matches());
                                default -> each;
                            });
                }
                yield new BatchResult.Written(
                        written.batch(),
                        commands,
                        written.created(),
                        written.comments(),
                        written.issues());
            }
            case BatchResult.NotWritten not ->
                    new BatchResult.NotWritten(
                            not.batch(), not.command(), IssuesWire.scrubbed(not.why(), token));
            case BatchResult.Conflict conflict -> conflict;
        };
    }

    // ---------------------------------------------------------------- helpers

    private static Object required(final Map<String, Object> parameters, final String name) {
        final Object value = parameters.get(name);
        if (value == null) {
            throw Parameters.invalid(name);
        }
        return value;
    }

    private static @Nullable ChangeToken optionalToken(
            final Map<String, Object> parameters, final String name) {
        final @Nullable String token = IssuesWire.optionalText(parameters, name);
        return token == null ? null : IssuesWire.token(token);
    }

    /** A change token the tracker answered, which must hold to the contract's bound. */
    private static String changeToken(final String token) {
        if (!IssuesProtocol.isCursor(token)) {
            throw new IllegalStateException("The tracker answered a change token beyond its bound");
        }
        return token;
    }

    /** Reads a parameter, answering {@code InvalidParameter} naming it when it is misshapen. */
    private static <T> T shaped(final String name, final Supplier<T> read) {
        try {
            return read.get();
        } catch (BuildReaderException ex) {
            throw Parameters.invalid(name);
        }
    }

    /** What a failed call says of itself, without the lent token. */
    /** Logs on stderr why a call failed in the adapter, the token never. */
    private static void told(final String why, final String token) {
        System.err.println("issues " + IssuesProtocol.scrubbed(why, token));
    }

    private static String said(final RuntimeException failure, final String token) {
        final String message = failure.getMessage();
        final String said =
                message == null || message.isBlank() ? failure.getClass().getName() : message;
        return IssuesProtocol.scrubbed(said, token);
    }

    /** The interface's error of a failure. */
    private static VarlinkException error(final Failure failure) {
        return new VarlinkException(
                IFACE + "." + IssuesWire.errorName(failure), IssuesWire.errorParameters(failure));
    }

    /** An issue on the wire with its size, kept while the tracker answers the same issue again. */
    private record Wired(Map<String, Object> entry, int size) {}

    /**
     * Issues as last put on the wire, by identity: a tracker that answers an unchanged issue with
     * the same object has it written and measured once, not on every read.
     */
    private final Map<Issue, Wired> wired = new java.util.IdentityHashMap<>();

    private void wired(final Pager pager, final String list, final Issue issue) throws IOException {
        Wired known;
        synchronized (wired) {
            known = wired.get(issue);
        }
        if (known == null) {
            final Map<String, Object> entry = IssuesWire.issue(issue);
            known = new Wired(entry, Json.write(entry).getBytes(StandardCharsets.UTF_8).length + 1);
            synchronized (wired) {
                if (wired.size() > 50_000) {
                    wired.clear();
                }
                wired.put(issue, known);
            }
        }
        pager.add(list, known.entry(), known.size());
    }

    /**
     * Answers a list in replies under the bound. Entries are added to named lists; one that would
     * take the reply past the budget ends it first, with {@code continues} true. Without {@code
     * more} nothing is split: the whole answer is the one last reply.
     */
    private static final class Pager {

        private final Replies replies;

        private final List<String> lists;

        private final @Nullable String counted;

        private final Map<String, Object> defaults;

        private Map<String, List<Object>> current = new LinkedHashMap<>();

        private long bytes;

        private int read;

        private boolean empty = true;

        Pager(
                final Replies replies,
                final List<String> lists,
                final @Nullable String counted,
                final Map<String, Object> defaults) {
            this.replies = replies;
            this.lists = lists;
            this.counted = counted;
            this.defaults = defaults;
            fresh();
        }

        private void fresh() {
            current = new LinkedHashMap<>();
            for (final String each : lists) {
                current.put(each, new ArrayList<>());
            }
            bytes = 0;
            empty = true;
        }

        void add(final String list, final Object entry) throws IOException {
            add(
                    list,
                    entry,
                    replies.streaming()
                            ? Json.write(entry).getBytes(StandardCharsets.UTF_8).length + 1
                            : 0);
        }

        void add(final String list, final Object entry, final int size) throws IOException {
            if (replies.streaming()) {
                if (size > REPLY_BUDGET) {
                    throw new IllegalArgumentException("An entry beyond what a reply holds");
                }
                if (!empty && bytes + size > REPLY_BUDGET) {
                    send(false, Map.of());
                }
                bytes += size;
            }
            Objects.requireNonNull(current.get(list), "a list of the reply").add(entry);
            empty = false;
            if (list.equals(counted)) {
                read++;
            }
        }

        void last(final Map<String, Object> extra) {
            send(true, extra);
        }

        boolean streaming() {
            return replies.streaming();
        }

        /** Sends what the page holds so far, which is nothing before the tracker answered. */
        void beat() {
            send(false, Map.of());
        }

        private void send(final boolean last, final Map<String, Object> extra) {
            final Map<String, Object> reply = new LinkedHashMap<>(current);
            reply.putAll(defaults);
            if (counted != null) {
                reply.put("read", Long.valueOf(read));
            }
            reply.put("continues", Boolean.valueOf(!last));
            reply.putAll(extra);
            try {
                if (last) {
                    replies.last(reply);
                } else {
                    replies.more(reply);
                }
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
            fresh();
        }
    }
}
