package org.fuin.porelo.issues.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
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
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ExtraService;
import org.fuin.porelo.contracts.adapter.issues.Asked;
import org.fuin.porelo.contracts.adapter.issues.AttachAnswer;
import org.fuin.porelo.contracts.adapter.issues.AttachRequest;
import org.fuin.porelo.contracts.adapter.issues.ChangedSinceAnswer;
import org.fuin.porelo.contracts.adapter.issues.ChangedSinceRequest;
import org.fuin.porelo.contracts.adapter.issues.CommentsAnswer;
import org.fuin.porelo.contracts.adapter.issues.CommentsRequest;
import org.fuin.porelo.contracts.adapter.issues.ExecuteAnswer;
import org.fuin.porelo.contracts.adapter.issues.ExecuteRequest;
import org.fuin.porelo.contracts.adapter.issues.FetchAnswer;
import org.fuin.porelo.contracts.adapter.issues.FetchRequest;
import org.fuin.porelo.contracts.adapter.issues.IssuesAnswer;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.contracts.adapter.issues.IssuesRequest;
import org.fuin.porelo.contracts.adapter.issues.IssuesRoutes;
import org.fuin.porelo.contracts.adapter.issues.IssuesServer;
import org.fuin.porelo.contracts.adapter.issues.LabelsAnswer;
import org.fuin.porelo.contracts.adapter.issues.LabelsRequest;
import org.fuin.porelo.contracts.adapter.issues.NotSupported;
import org.fuin.porelo.contracts.adapter.issues.Operation;
import org.fuin.porelo.contracts.adapter.issues.ReloadAnswer;
import org.fuin.porelo.contracts.adapter.issues.ReloadRequest;
import org.fuin.porelo.contracts.adapter.issues.SchemaAnswer;
import org.fuin.porelo.contracts.adapter.issues.SchemaRequest;
import org.fuin.porelo.contracts.adapter.issues.UnlistedAnswer;
import org.fuin.porelo.contracts.adapter.issues.UnlistedRequest;
import org.fuin.porelo.contracts.adapter.issues.WholeBoardAnswer;
import org.fuin.porelo.contracts.adapter.issues.WholeBoardRequest;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Comment;
import org.fuin.porelo.issues.api.model.FetchedAttachment;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.IssueSet;
import org.fuin.porelo.issues.api.view.Related;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * The commands-and-views issues service, the contract {@code Issues}, as an adapter built on
 * porelo-build-api serves it beside Porelo's own: given to {@code BuildMain.run} or {@code
 * BuildServer}, it holds the describe to {@link IssuesContract#CONTRACT} and answers the calls from
 * the tracker its source opens for each, since the board and the token come with every call and the
 * adapter keeps neither.
 *
 * <p>A read may be asked as a stream: each answer holds under 1 MiB of JSON, {@code continues} says
 * whether another follows, {@code read} counts the issues sent so far and {@code token} comes with
 * the last answer alone. A call that did not ask for a stream is answered in one answer. A {@link
 * TrackerException} answers the contract's error of its failure's case, with the lent token taken
 * out of every text. A batch is answered with its results always; what an adapter that fails is
 * not, since nothing says what was written, answers {@code Internal}.
 *
 * <p>While the tracker works on a call asked as a stream, an answer of nothing new goes out at
 * least every {@link #BEAT}, which the contract allows: an empty page with {@code continues} true
 * and the count unchanged. A caller's wait for one answer therefore holds for a read or batch of
 * any length, as long as it is at least twice that.
 */
public final class IssuesService implements ExtraService {

    /** The room an answer leaves for its envelope and for the members that are no list entries. */
    private static final int HEADROOM = 64 * 1024;

    /** What the entries of one answer may add up to. */
    static final int REPLY_BUDGET = IssuesProtocol.MAX_TEXT_BYTES - HEADROOM;

    /** How long the tracker may work before an answer of nothing new goes out. */
    static final Duration BEAT = Duration.ofSeconds(10);

    /** What a failure's message in a result is cut to when the result would not fit an answer. */
    static final int CUT_MESSAGE = 200;

    private final BiFunction<Access, BoardRef, IssueTracker> trackers;

    private final Duration beat;

    private final Lines lines;

    private final UnaryOperator<Runnable> carried;

    /** Where the service's log lines go. */
    @FunctionalInterface
    public interface Lines {

        /** Prints each line on standard error and hands it on nowhere. */
        Lines PRINTED = (whole, own) -> System.err.println(whole);

        /**
         * Takes one line, without the lent token in either form.
         *
         * @param whole the line to print on this machine; it may repeat a tracker's words, and so
         *     an issue's
         * @param own the service's own words of it alone, for what leaves the machine
         */
        void line(String whole, String own);
    }

    /**
     * Serves the trackers a source opens.
     *
     * @param trackers opens the tracker of one board for the access one call lends; nothing is sent
     *     to the tracker yet
     */
    public IssuesService(final BiFunction<Access, BoardRef, IssueTracker> trackers) {
        this(trackers, Lines.PRINTED, UnaryOperator.identity());
    }

    /**
     * Serves the trackers a source opens, for an adapter that records what it does.
     *
     * @param trackers opens the tracker of one board for the access one call lends
     * @param lines where the log lines go
     * @param carried asked on a call's own thread with the work another thread is to run for it;
     *     gives back what that thread runs, so that the call's context comes along
     */
    public IssuesService(
            final BiFunction<Access, BoardRef, IssueTracker> trackers,
            final Lines lines,
            final UnaryOperator<Runnable> carried) {
        this(trackers, BEAT, lines, carried);
    }

    /**
     * Serves the trackers a source opens, beating at the given pace.
     *
     * @param trackers opens the tracker of one board for the access one call lends
     * @param beat how long the tracker may work before a reply of nothing new goes out
     */
    IssuesService(final BiFunction<Access, BoardRef, IssueTracker> trackers, final Duration beat) {
        this(trackers, beat, Lines.PRINTED, UnaryOperator.identity());
    }

    private IssuesService(
            final BiFunction<Access, BoardRef, IssueTracker> trackers,
            final Duration beat,
            final Lines lines,
            final UnaryOperator<Runnable> carried) {
        this.trackers = Objects.requireNonNull(trackers, "trackers");
        this.beat = Objects.requireNonNull(beat, "beat");
        this.lines = Objects.requireNonNull(lines, "lines");
        this.carried = Objects.requireNonNull(carried, "carried");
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
     * @return {@link IssuesContract#CONTRACT}
     */
    @Override
    public Contract contract() {
        return IssuesContract.CONTRACT;
    }

    /**
     * Returns the routes of every call of the contract. The server refuses a call of a function the
     * describe leaves out before a route runs.
     *
     * @param description the adapter's describe, checked
     * @return the routes, all open to the socket's owner alone
     */
    @Override
    public ContractRoutes routes(final AdapterDescription description) {
        return IssuesRoutes.of(new Served(), operation -> Allowed.OWNER, Guard.none());
    }

    /** What answers one call once its access and board were read. */
    @FunctionalInterface
    private interface Body<T> {
        T answer(Supplier<IssueTracker> tracker, String token) throws IOException;
    }

    /**
     * Reads the access and the board, runs a call and makes its failures the contract's errors. The
     * tracker is opened only when the body asks for it, so a misshapen parameter reaches no
     * tracker.
     */
    private <T> T answering(
            final Operation operation,
            final org.fuin.porelo.contracts.adapter.issues.Access lent,
            final String named,
            final Body<T> body)
            throws IOException {
        final Access access = shaped("access", () -> IssuesWire.access(lent));
        final BoardRef board = shaped("board", () -> IssuesWire.board(named));
        try {
            return body.answer(() -> trackers.apply(access, board), access.token());
        } catch (ContractException | IOException passed) {
            throw passed;
        } catch (UncheckedIOException ex) {
            // The caller is gone.
            throw ex.getCause();
        } catch (TrackerException ex) {
            throw IssuesWire.error(IssuesWire.scrubbed(ex.failure(), access.token()));
        } catch (FunctionNotSupported ex) {
            throw new NotSupported(ex.function(), null, "The board takes no such call");
        } catch (RuntimeException ex) {
            final StackTraceElement[] at = ex.getStackTrace();
            final String own =
                    operation.call() + " failed in the adapter: " + ex.getClass().getName();
            final String where = at.length > 0 ? " at " + at[0] : "";
            told(own + ": " + ex.getMessage() + where, own + where, access.token());
            throw IssuesWire.error(new Failure.Internal(said(ex, access.token())));
        }
    }

    /** The calls of the contract. */
    private final class Served implements IssuesServer {

        // ------------------------------------------------------------ the reads

        @Override
        public SchemaAnswer schema(final Call<SchemaRequest> call) throws IOException {
            final SchemaRequest request = call.request();
            return answering(
                    Operation.SCHEMA,
                    request.access(),
                    request.board(),
                    (tracker, token) ->
                            new SchemaAnswer(
                                    IssuesWire.schema(tracker.get().read(new View.BoardSchema()))));
        }

        @Override
        public void wholeBoard(
                final Call<WholeBoardRequest> call, final Answers<? super WholeBoardAnswer> answers)
                throws IOException {
            final WholeBoardRequest request = call.request();
            answering(
                    Operation.WHOLE_BOARD,
                    request.access(),
                    request.board(),
                    (tracker, token) ->
                            board(tracker, answers, new View.WholeBoard(), WholeBoardAnswer::new));
        }

        @Override
        public void reload(
                final Call<ReloadRequest> call, final Answers<? super ReloadAnswer> answers)
                throws IOException {
            final ReloadRequest request = call.request();
            answering(
                    Operation.RELOAD,
                    request.access(),
                    request.board(),
                    (tracker, token) ->
                            board(tracker, answers, new View.Reload(), ReloadAnswer::new));
        }

        @Override
        public void unlisted(
                final Call<UnlistedRequest> call, final Answers<? super UnlistedAnswer> answers)
                throws IOException {
            final UnlistedRequest request = call.request();
            answering(
                    Operation.UNLISTED,
                    request.access(),
                    request.board(),
                    (tracker, token) -> {
                        final Entries<org.fuin.porelo.contracts.adapter.issues.Issue> issues =
                                new Entries<>();
                        final Pager<UnlistedAnswer> pager =
                                new Pager<>(
                                        answers,
                                        read ->
                                                new UnlistedAnswer(
                                                        issues.page(), Map.of(), read, true),
                                        issues);
                        final UnlistedContent content =
                                working(pager, () -> tracker.get().read(new View.Unlisted()));
                        for (final Issue each : content.issues()) {
                            pager.counted(issues, IssuesWire.issue(each));
                        }
                        pager.last(
                                read ->
                                        new UnlistedAnswer(
                                                issues.page(),
                                                failed(content.failed(), token),
                                                read,
                                                false));
                        return DONE;
                    });
        }

        @Override
        public void issues(
                final Call<IssuesRequest> call, final Answers<? super IssuesAnswer> answers)
                throws IOException {
            final IssuesRequest request = call.request();
            answering(
                    Operation.ISSUES,
                    request.access(),
                    request.board(),
                    (tracker, token) -> {
                        final List<IssueRef> refs =
                                shaped(
                                        "refs",
                                        () ->
                                                IssuesWire.each(
                                                        request.refs(), IssuesWire::reference));
                        final Set<Related> related =
                                shaped("related", () -> IssuesWire.related(request.related()));
                        final Entries<Asked> issues = new Entries<>();
                        final Entries<String> missing = new Entries<>();
                        final Pager<IssuesAnswer> pager =
                                new Pager<>(
                                        answers,
                                        read ->
                                                new IssuesAnswer(
                                                        issues.page(), missing.page(), read, true),
                                        issues,
                                        missing);
                        final IssueSet set =
                                working(
                                        pager,
                                        () -> tracker.get().read(new View.Issues(refs, related)));
                        // The asked ones in the order asked, then what else came with them, in a
                        // fixed order.
                        final Set<IssueRef> sent = new HashSet<>();
                        for (final IssueRef ask : refs) {
                            final @Nullable Issue issue = set.issues().get(ask);
                            if (issue != null && sent.add(ask)) {
                                pager.counted(issues, asked(ask, issue));
                            }
                        }
                        final List<Map.Entry<IssueRef, Issue>> others = new ArrayList<>();
                        for (final Map.Entry<IssueRef, Issue> entry : set.issues().entrySet()) {
                            if (!sent.contains(entry.getKey())) {
                                others.add(entry);
                            }
                        }
                        others.sort(Comparator.comparing(entry -> entry.getKey().value()));
                        for (final Map.Entry<IssueRef, Issue> entry : others) {
                            pager.counted(issues, asked(entry.getKey(), entry.getValue()));
                        }
                        for (final IssueRef each : set.missing()) {
                            pager.add(missing, each.value());
                        }
                        pager.last(
                                read ->
                                        new IssuesAnswer(
                                                issues.page(), missing.page(), read, false));
                        return DONE;
                    });
        }

        @Override
        public void changedSince(
                final Call<ChangedSinceRequest> call,
                final Answers<? super ChangedSinceAnswer> answers)
                throws IOException {
            final ChangedSinceRequest request = call.request();
            answering(
                    Operation.CHANGED_SINCE,
                    request.access(),
                    request.board(),
                    (tracker, token) -> {
                        final ChangeToken since =
                                shaped("since", () -> IssuesWire.token(request.since()));
                        final Entries<org.fuin.porelo.contracts.adapter.issues.Issue> changed =
                                new Entries<>();
                        final Entries<String> gone = new Entries<>();
                        final Pager<ChangedSinceAnswer> pager =
                                new Pager<>(
                                        answers,
                                        read ->
                                                new ChangedSinceAnswer(
                                                        changed.page(),
                                                        gone.page(),
                                                        false,
                                                        Map.of(),
                                                        read,
                                                        true,
                                                        null),
                                        changed,
                                        gone);
                        final Changes changes =
                                working(
                                        pager,
                                        () -> tracker.get().read(new View.ChangedSince(since)));
                        for (final Issue each : changes.changed()) {
                            wired(pager, changed, each);
                        }
                        for (final IssueRef each : changes.gone()) {
                            pager.add(gone, each.value());
                        }
                        pager.last(
                                read ->
                                        new ChangedSinceAnswer(
                                                changed.page(),
                                                gone.page(),
                                                changes.whole(),
                                                failed(changes.failed(), token),
                                                read,
                                                false,
                                                changeToken(changes.token().value())));
                        return DONE;
                    });
        }

        @Override
        public void comments(
                final Call<CommentsRequest> call, final Answers<? super CommentsAnswer> answers)
                throws IOException {
            final CommentsRequest request = call.request();
            answering(
                    Operation.COMMENTS,
                    request.access(),
                    request.board(),
                    (tracker, token) -> {
                        final IssueRef issue =
                                shaped("issue", () -> IssuesWire.reference(request.issue()));
                        final Entries<org.fuin.porelo.contracts.adapter.issues.Comment> comments =
                                new Entries<>();
                        final Pager<CommentsAnswer> pager =
                                new Pager<>(
                                        answers,
                                        read -> new CommentsAnswer(comments.page(), true),
                                        comments);
                        final List<Comment> all =
                                working(pager, () -> tracker.get().read(new View.Comments(issue)));
                        for (final Comment each : all) {
                            pager.add(comments, IssuesWire.comment(each));
                        }
                        pager.last(read -> new CommentsAnswer(comments.page(), false));
                        return DONE;
                    });
        }

        @Override
        public LabelsAnswer labels(final Call<LabelsRequest> call) throws IOException {
            final LabelsRequest request = call.request();
            return answering(
                    Operation.LABELS,
                    request.access(),
                    request.board(),
                    (tracker, token) -> {
                        final ScopeRef scope = new ScopeRef(request.scope());
                        return new LabelsAnswer(
                                IssuesWire.each(
                                        tracker.get().read(new View.Labels(scope)),
                                        IssuesWire::label));
                    });
        }

        // ------------------------------------------------------------ the attachments

        @Override
        public void attach(
                final Call<AttachRequest> call, final Answers<? super AttachAnswer> answers)
                throws IOException {
            final AttachRequest request = call.request();
            answering(
                    Operation.ATTACH,
                    request.access(),
                    request.board(),
                    (tracker, token) -> {
                        final IssueRef issue =
                                shaped("issue", () -> IssuesWire.reference(request.issue()));
                        final Path path = IssuesWire.path(request.path());
                        final Pager<AttachAnswer> pager =
                                new Pager<>(answers, read -> new AttachAnswer(null, true));
                        final URI url =
                                working(
                                        pager,
                                        () ->
                                                tracker.get()
                                                        .attach(
                                                                issue,
                                                                path,
                                                                request.name(),
                                                                request.contentType()));
                        pager.last(read -> new AttachAnswer(url.toString(), false));
                        return DONE;
                    });
        }

        @Override
        public void fetch(final Call<FetchRequest> call, final Answers<? super FetchAnswer> answers)
                throws IOException {
            final FetchRequest request = call.request();
            answering(
                    Operation.FETCH,
                    request.access(),
                    request.board(),
                    (tracker, token) -> {
                        final IssueRef issue =
                                shaped("issue", () -> IssuesWire.reference(request.issue()));
                        final URI address = IssuesWire.address(request.url());
                        final Path into = IssuesWire.path(request.into());
                        final Pager<FetchAnswer> pager =
                                new Pager<>(
                                        answers, read -> new FetchAnswer(null, null, null, true));
                        // Nobody takes the file of a caller that is gone.
                        final FetchedAttachment fetched =
                                working(
                                        pager,
                                        () -> tracker.get().fetch(issue, address, into),
                                        Thread::interrupt);
                        pager.last(
                                read ->
                                        new FetchAnswer(
                                                fetched.name(),
                                                fetched.contentType(),
                                                fetched.size(),
                                                false));
                        return DONE;
                    });
        }

        // ------------------------------------------------------------ the write

        @Override
        public void execute(
                final Call<ExecuteRequest> call, final Answers<? super ExecuteAnswer> answers)
                throws IOException {
            final ExecuteRequest request = call.request();
            answering(
                    Operation.EXECUTE,
                    request.access(),
                    request.board(),
                    (tracker, token) -> {
                        final List<Batch> batches =
                                shaped(
                                        "batches",
                                        () ->
                                                IssuesWire.each(
                                                        request.batches(), IssuesWire::batch));
                        final Duration within =
                                shaped(
                                        "withinMillis",
                                        () -> IssuesWire.within(request.withinMillis()));
                        final Entries<org.fuin.porelo.contracts.adapter.issues.BatchResult>
                                entries = new Entries<>();
                        final Pager<ExecuteAnswer> pager =
                                new Pager<>(
                                        answers,
                                        read -> new ExecuteAnswer(entries.page(), true),
                                        entries);
                        final List<BatchResult> results =
                                working(pager, () -> tracker.get().execute(batches, within));
                        inPlace(results, batches, token);
                        for (final BatchResult each : results) {
                            pager.add(entries, fitting(scrubbed(each, token)));
                        }
                        pager.last(read -> new ExecuteAnswer(entries.page(), false));
                        return DONE;
                    });
        }
    }

    /** What a body that sent its answers itself gives back. */
    private static final Object DONE = new Object();

    /** Makes the answer of a whole board's page. */
    @FunctionalInterface
    private interface BoardPage<A> {
        A of(
                List<org.fuin.porelo.contracts.adapter.issues.Issue> issues,
                long read,
                boolean continues,
                @Nullable String token);
    }

    /** Answers the whole board a view reads, in pages. */
    private <A extends WireRecord> Object board(
            final Supplier<IssueTracker> tracker,
            final Answers<? super A> answers,
            final View<BoardContent> view,
            final BoardPage<A> page)
            throws IOException {
        final Entries<org.fuin.porelo.contracts.adapter.issues.Issue> issues = new Entries<>();
        final Pager<A> pager =
                new Pager<>(answers, read -> page.of(issues.page(), read, true, null), issues);
        final BoardContent content = working(pager, () -> tracker.get().read(view));
        for (final Issue each : content.issues()) {
            wired(pager, issues, each);
        }
        pager.last(
                read -> page.of(issues.page(), read, false, changeToken(content.token().value())));
        return DONE;
    }

    private static Asked asked(final IssueRef asked, final Issue issue) {
        return new Asked(asked.value(), IssuesWire.issue(issue));
    }

    /** Refuses results that are not one for each batch, in the batches' order. */
    private void inPlace(
            final List<BatchResult> results, final List<Batch> batches, final String token) {
        if (results.size() != batches.size()) {
            final String own =
                    "Execute: the tracker answered "
                            + results.size()
                            + " result(s) for "
                            + batches.size()
                            + " batch(es)";
            told(own, own, token);
            throw IssuesWire.error(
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
                        "Execute: the tracker answered a batch in the place of another",
                        token);
                throw IssuesWire.error(
                        new Failure.Internal(
                                "The tracker answered the results in another order than the"
                                        + " batches"));
            }
        }
    }

    /**
     * A result as one reply holds it: one whose issues as they stand after the write would take it
     * past the reply's budget is sent without them, which the interface allows; the caller reads
     * them by name.
     */
    private org.fuin.porelo.contracts.adapter.issues.BatchResult fitting(final BatchResult result) {
        final org.fuin.porelo.contracts.adapter.issues.BatchResult wire =
                IssuesWire.batchResult(result);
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
        final org.fuin.porelo.contracts.adapter.issues.BatchResult without =
                IssuesWire.batchResult(bare);
        if (fits(without)) {
            return without;
        }
        final org.fuin.porelo.contracts.adapter.issues.BatchResult cut =
                IssuesWire.batchResult(cut(bare));
        if (fits(cut)) {
            return cut;
        }
        // Even its commands' words do not fit: what each did is no longer sent, so each is
        // unknown, and the caller reads before it writes again rather than losing the batch.
        final String took =
                " took "
                        + size(cut)
                        + " bytes even cut, past a reply's "
                        + REPLY_BUDGET
                        + ": every command answered unknown";
        lines.line(
                "issues Execute: the result of batch " + result.batch().value() + took,
                "issues Execute: the result of a batch" + took);
        return IssuesWire.batchResult(unknown(bare));
    }

    private static boolean fits(final org.fuin.porelo.contracts.adapter.issues.BatchResult wire) {
        return size(wire) < REPLY_BUDGET;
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
    private static Map<String, org.fuin.porelo.contracts.adapter.issues.Failure> failed(
            final Map<ScopeRef, Failure> failed, final String token) {
        final Map<ScopeRef, Failure> scrubbed = new LinkedHashMap<>();
        failed.forEach((scope, why) -> scrubbed.put(scope, IssuesWire.scrubbed(why, token)));
        return IssuesWire.failed(scrubbed);
    }

    /**
     * Runs the tracker's work, sending a reply of nothing new at least every {@link #beat} while it
     * works, so the caller's wait for one reply holds for work of any length.
     */
    private <T> T working(final Pager<?> pager, final Supplier<T> work) {
        // A write is never cut: its outcome would be unknown.
        return working(pager, work, worker -> {});
    }

    /** As without {@code gone}, which is told the work's thread when the caller is gone. */
    private <T> T working(
            final Pager<?> pager, final Supplier<T> work, final Consumer<Thread> gone) {
        if (!pager.streaming()) {
            return work.get();
        }
        final CompletableFuture<T> done = new CompletableFuture<>();
        final Runnable run =
                carried.apply(
                        () -> {
                            try {
                                done.complete(work.get());
                            } catch (Throwable failed) {
                                done.completeExceptionally(failed);
                            }
                        });
        final Thread worker = Thread.ofVirtual().name("issues-tracker-work").start(run);
        try {
            while (true) {
                try {
                    return done.get(beat.toNanos(), TimeUnit.NANOSECONDS);
                } catch (TimeoutException stillWorking) {
                    try {
                        beat(pager);
                    } catch (UncheckedIOException ex) {
                        gone.accept(worker);
                        throw ex;
                    }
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

    /** Tells a waiting caller that the tracker still works. */
    private static void beat(final Pager<?> pager) {
        try {
            pager.beat();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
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

    /** A change token the tracker answered, which must hold to the contract's bound. */
    private static String changeToken(final String token) {
        if (!IssuesProtocol.isCursor(token)) {
            throw new IllegalStateException("The tracker answered a change token beyond its bound");
        }
        return token;
    }

    /** Reads a parameter, answering {@code InvalidParameter} naming it when its type refuses it. */
    private static <T> T shaped(final String name, final Supplier<T> read) {
        try {
            return read.get();
        } catch (BuildReaderException ex) {
            // Named by its place alone: what was sent may hold the token.
            throw new InvalidParameter(name);
        }
    }

    /**
     * Logs why a call failed in the adapter, whole and in the service's own words, the token never.
     */
    private void told(final String whole, final String own, final String token) {
        lines.line(
                "issues " + IssuesProtocol.scrubbed(whole, token),
                "issues " + IssuesProtocol.scrubbed(own, token));
    }

    private static String said(final RuntimeException failure, final String token) {
        final String message = failure.getMessage();
        final String said =
                message == null || message.isBlank() ? failure.getClass().getName() : message;
        return IssuesProtocol.scrubbed(said, token);
    }

    /** How many bytes a value of an answer takes as JSON. */
    private static int size(final Object value) {
        final Object document = value instanceof WireRecord wire ? wire.toDocument() : value;
        return Json.write(document).getBytes(StandardCharsets.UTF_8).length;
    }

    /** An issue on the wire with its size, kept while the tracker answers the same issue again. */
    private record Wired(org.fuin.porelo.contracts.adapter.issues.Issue entry, int size) {}

    /**
     * Issues as last put on the wire, by identity: a tracker that answers an unchanged issue with
     * the same object has it mapped and measured once, not on every read.
     */
    private final Map<Issue, Wired> wired = new IdentityHashMap<>();

    private void wired(
            final Pager<?> pager,
            final Entries<org.fuin.porelo.contracts.adapter.issues.Issue> list,
            final Issue issue)
            throws IOException {
        Wired known;
        synchronized (wired) {
            known = wired.get(issue);
        }
        if (known == null) {
            final org.fuin.porelo.contracts.adapter.issues.Issue entry = IssuesWire.issue(issue);
            known = new Wired(entry, size(entry) + 1);
            synchronized (wired) {
                if (wired.size() > 50_000) {
                    wired.clear();
                }
                wired.put(issue, known);
            }
        }
        pager.counted(list, known.entry(), known.size());
    }

    /** One list of an answer while its page fills. */
    private static final class Entries<T> {

        private List<T> page = new ArrayList<>();

        List<T> page() {
            return page;
        }

        private void fresh() {
            page = new ArrayList<>();
        }
    }

    /**
     * Answers lists in pages under the bound. Entries are added to a list; one that would take the
     * page past the budget ends it first, with {@code continues} true. A call that asked for no
     * stream is not split: the whole answer is the one last page.
     */
    private static final class Pager<A extends WireRecord> {

        private final Answers<? super A> answers;

        private final LongFunction<A> more;

        private final List<Entries<?>> lists;

        private long bytes;

        private long read;

        private boolean empty = true;

        /**
         * Starts the first page.
         *
         * @param answers where the pages go
         * @param more makes a page others follow from the lists and the count of what was read
         * @param lists the lists a page holds, emptied once it is sent
         */
        Pager(
                final Answers<? super A> answers,
                final LongFunction<A> more,
                final Entries<?>... lists) {
            this.answers = answers;
            this.more = more;
            this.lists = List.of(lists);
        }

        <T> void add(final Entries<T> list, final T entry) throws IOException {
            add(list, entry, answers.streaming() ? size(entry) + 1 : 0);
        }

        /** Adds an issue, which {@code read} counts. */
        <T> void counted(final Entries<T> list, final T entry) throws IOException {
            add(list, entry);
            read++;
        }

        <T> void counted(final Entries<T> list, final T entry, final int size) throws IOException {
            add(list, entry, size);
            read++;
        }

        private <T> void add(final Entries<T> list, final T entry, final int size)
                throws IOException {
            if (answers.streaming()) {
                if (size > REPLY_BUDGET) {
                    throw new IllegalArgumentException("An entry beyond what a reply holds");
                }
                if (!empty && bytes + size > REPLY_BUDGET) {
                    beat();
                }
                bytes += size;
            }
            list.page().add(entry);
            empty = false;
        }

        boolean streaming() {
            return answers.streaming();
        }

        /** Sends what the page holds so far, which is nothing before the tracker answered. */
        void beat() throws IOException {
            answers.more(more.apply(read));
            lists.forEach(Entries::fresh);
            bytes = 0;
            empty = true;
        }

        void last(final LongFunction<A> last) throws IOException {
            answers.last(last.apply(read));
        }
    }
}
