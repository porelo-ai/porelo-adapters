package org.fuin.porelo.issues.api;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;
import java.util.function.ToLongFunction;
import org.fuin.porelo.build.api.BuildReaderException;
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
import org.fuin.porelo.contracts.adapter.issues.IssuesClient;
import org.fuin.porelo.contracts.adapter.issues.IssuesRequest;
import org.fuin.porelo.contracts.adapter.issues.LabelsAnswer;
import org.fuin.porelo.contracts.adapter.issues.LabelsRequest;
import org.fuin.porelo.contracts.adapter.issues.Operation;
import org.fuin.porelo.contracts.adapter.issues.ReloadAnswer;
import org.fuin.porelo.contracts.adapter.issues.ReloadRequest;
import org.fuin.porelo.contracts.adapter.issues.SchemaRequest;
import org.fuin.porelo.contracts.adapter.issues.UnlistedAnswer;
import org.fuin.porelo.contracts.adapter.issues.UnlistedRequest;
import org.fuin.porelo.contracts.adapter.issues.WholeBoardAnswer;
import org.fuin.porelo.contracts.adapter.issues.WholeBoardRequest;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.CallFailedException;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.HttpClient.Answered;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Comment;
import org.fuin.porelo.issues.api.model.FetchedAttachment;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.IssueSet;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * The client side of the contract {@code Issues}: one board of one tracker, reached through an
 * adapter's connection with the access lent for it. Each call sends the access and the board; the
 * token is in the call's parameters alone and in no message this class builds. A read is asked as a
 * stream and its answers are gathered into the one answer, in order, with {@link Progress} told as
 * they arrive. A failure of a read arrives as the {@link TrackerException} of the same {@link
 * Failure}.
 *
 * <p>A batch is sent once, and its results arrive as a stream. When a batch's result did not
 * arrive, because the call timed out, the connection broke with the request out, the adapter failed
 * or answered out of the interface's shape, nothing says what was written: every command of that
 * batch is then {@link CommandResult.Unknown}, and the caller reads before it writes again; {@code
 * execute} never throws once the call is sent. A read's reply that is no answer of the interface is
 * the adapter's fault, refused as {@link BuildReaderException}. A connection whose replies can no
 * longer be told apart is closed.
 *
 * <p>A call takes at most {@link #MOST_REPLIES} replies, each within the time for one reply, and
 * over a connection of its own no longer than its own time and {@link #HANGS} in all; an adapter
 * that answers beyond either is cut off. The adapter sends a reply of nothing new while its tracker
 * works, so a long read or batch never waits longer than that for a reply.
 *
 * <p>One call at a time: a call waits for the one before it on the same tracker, since the replies
 * of two calls on one connection could not be told apart.
 *
 * <p>The connection is the caller's to open; it is closed with this tracker.
 */
public final class InstalledIssueTracker implements IssueTracker, AutoCloseable {

    private static final System.Logger LOG =
            System.getLogger(InstalledIssueTracker.class.getName());

    /** What a message of an adapter is cut to, so that an answer cannot flood a log. */
    private static final int MESSAGE_LENGTH = 500;

    /**
     * The most replies one call takes: a whole board of the largest size the planner keeps is far
     * fewer pages, and a call of the longest a tracker takes is far fewer replies of nothing new.
     * With {@link #LARGEST_ANSWER}, it bounds what one answer takes in memory.
     */
    static final int MOST_REPLIES = 1024;

    /** The most one answer or one event of an answer may hold. */
    static final int LARGEST_ANSWER = 4 * 1024 * 1024;

    /** How long an adapter reached directly may take for one answer. */
    private static final Duration ANSWER = Duration.ofSeconds(30);

    /** How long the adapter takes at most for a read, all its requests together. */
    static final Duration READ = Duration.ofSeconds(300);

    /** What a call is given beyond its own time before its adapter counts as hanging. */
    static final Duration HANGS = Duration.ofSeconds(30);

    /** The longest a read may take in all. */
    private static final Duration MOST_READ = READ.plus(HANGS);

    /** Why a command whose result did not arrive is not known. */
    private static final Failure NO_ANSWER =
            new Failure.Unreachable("The adapter's answer to the write did not arrive");

    private final Line line;

    private final int mostReplies;

    private final Access access;

    private final BoardRef board;

    private final Duration single;

    private final Duration eachReply;

    private final Duration mostRead;

    private final Duration hangs;

    /**
     * Reaches a board with the default time for each answer.
     *
     * @param client the connection to the adapter, which serves the contract {@code Issues}
     * @param access where the tracker is and the token lent
     * @param board the board
     */
    public InstalledIssueTracker(
            final HttpClient client, final Access access, final BoardRef board) {
        this(client, access, board, ANSWER);
    }

    /**
     * Reaches a board.
     *
     * @param client the connection to the adapter, which serves the contract {@code Issues}
     * @param access where the tracker is and the token lent
     * @param board the board
     * @param eachReply how long the adapter may take for each answer of a stream
     */
    public InstalledIssueTracker(
            final HttpClient client,
            final Access access,
            final BoardRef board,
            final Duration eachReply) {
        this(connection(client), access, board, ANSWER, eachReply, MOST_READ, HANGS, MOST_REPLIES);
    }

    /**
     * Reaches a board over the adapter's line.
     *
     * @param line how a call reaches the adapter
     * @param access where the tracker is and the token lent
     * @param board the board
     * @param single how long the adapter may take for a call that answers once
     * @param eachReply how long the adapter may take for each answer of a stream
     * @param mostRead how long a read may take in all
     * @param hangs what a write is given beyond its own time
     * @param mostReplies the most answers one call takes
     */
    InstalledIssueTracker(
            final Line line,
            final Access access,
            final BoardRef board,
            final Duration single,
            final Duration eachReply,
            final Duration mostRead,
            final Duration hangs,
            final int mostReplies) {
        this.line = line;
        this.access = access;
        this.board = board;
        this.single = single;
        this.eachReply = eachReply;
        this.mostRead = mostRead;
        this.hangs = hangs;
        this.mostReplies = mostReplies;
    }

    /**
     * One answer of a stream.
     *
     * @param answered the answer and the members it was sent with
     * @param last whether it came as the stream's last
     * @param <A> the answer
     */
    record Event<A extends WireRecord>(Answered<A> answered, boolean last) {

        A value() {
            return answered.value();
        }
    }

    /**
     * A call that answers once.
     *
     * @param <A> the answer
     */
    @FunctionalInterface
    interface Asking<A> {
        A ask(IssuesClient client) throws CallFailedException;
    }

    /**
     * A call that answers as a stream. It is asked of the connection, since the contract's own
     * client keeps to itself which members the last answer was sent with.
     *
     * @param <A> one answer
     */
    @FunctionalInterface
    interface Streaming<A extends WireRecord> {
        @Nullable Answered<A> ask(HttpClient client, Predicate<Answered<A>> more)
                throws CallFailedException;
    }

    /**
     * The adapter's line: how a call reaches it. An error the adapter answers is thrown as the
     * {@link ContractException} of its name; a call that broke off or took too long throws any
     * other runtime exception.
     */
    interface Line {

        /**
         * Asks once.
         *
         * @param token the token lent, which no message may hold
         * @param asking the call
         * @param <A> the answer
         * @return the answer
         */
        <A> A call(String token, Asking<A> asking);

        /**
         * Asks for a stream and hands each answer on, in order.
         *
         * @param token the token lent, which no message may hold
         * @param write whether the call may write
         * @param streaming the call
         * @param each takes each answer; what it throws ends the call
         * @param <A> one answer
         */
        <A extends WireRecord> void stream(
                String token, boolean write, Streaming<A> streaming, Consumer<Event<A>> each);

        /** Gives up the line whose answers can no longer be told apart; never throws. */
        void abandon();
    }

    /**
     * A line over one connection, which closes with it.
     *
     * @param client the connection
     * @return the line
     */
    static Line connection(final HttpClient client) {
        return new Line() {
            @Override
            public <A> A call(final String token, final Asking<A> asking) {
                try {
                    return asking.ask(new IssuesClient(client));
                } catch (CallFailedException ex) {
                    throw brokenOff(ex);
                }
            }

            @Override
            public <A extends WireRecord> void stream(
                    final String token,
                    final boolean write,
                    final Streaming<A> streaming,
                    final Consumer<Event<A>> each) {
                final @Nullable Answered<A> last;
                try {
                    last =
                            streaming.ask(
                                    client,
                                    answered -> {
                                        each.accept(new Event<>(answered, false));
                                        return true;
                                    });
                } catch (CallFailedException ex) {
                    throw brokenOff(ex);
                }
                if (last != null) {
                    each.accept(new Event<>(last, true));
                }
            }

            @Override
            public void abandon() {
                client.close();
            }
        };
    }

    /** What a call without a whole answer is thrown as; the cause may hold what was sent. */
    private static BuildReaderException brokenOff(final CallFailedException ex) {
        return new BuildReaderException(
                switch (ex.why()) {
                    case ANSWER_DEADLINE -> "The adapter did not answer in time";
                    case WHOLE_DEADLINE -> "The adapter's answer took too long";
                    case TOO_MANY_ANSWERS -> "The adapter answered too many times";
                    default -> "The adapter failed: " + ex.getMessage();
                });
    }

    /** The limits of a call that answers once. */
    private Limits once() {
        return new Limits(null, single, null, LARGEST_ANSWER);
    }

    /** The limits of a stream that may take the given time in all. */
    private Limits stream(final Duration whole) {
        return new Limits(eachReply, whole, Long.valueOf(mostReplies), LARGEST_ANSWER);
    }

    @Override
    public synchronized <R> R read(final View<R> view, final Progress progress) {
        final Object answer =
                asking(
                        () ->
                                switch (view) {
                                    case View.BoardSchema schema -> schema();
                                    case View.WholeBoard whole -> wholeBoard(progress);
                                    case View.Reload reload -> reload(progress);
                                    case View.Unlisted unlisted -> unlisted(progress);
                                    case View.Issues issues -> issues(issues, progress);
                                    case View.ChangedSince since -> changedSince(since, progress);
                                    case View.Comments comments -> comments(comments);
                                    case View.Labels labels -> labels(labels);
                                });
        @SuppressWarnings("unchecked")
        final R typed = (R) answer;
        return typed;
    }

    /**
     * Sends the batches once and gathers their results from the replies. Once the call is sent it
     * never throws: a batch whose result did not arrive whole and well-formed has every command
     * {@link CommandResult.Unknown}, since the adapter may have written it.
     */
    @Override
    public synchronized List<BatchResult> execute(
            final List<Batch> batches, final Duration within) {
        final ExecuteRequest request =
                new ExecuteRequest(
                        IssuesWire.access(access),
                        board.value(),
                        IssuesWire.each(batches, IssuesWire::batch),
                        IssuesWire.withinMillis(within));
        final Limits limits = stream(within.plus(hangs));
        final List<BatchResult> arrived = new ArrayList<>();
        final boolean[] ended = {false};
        try {
            line.<ExecuteAnswer>stream(
                    access.token(),
                    true,
                    (client, more) ->
                            client.stream(
                                    Operation.EXECUTE, request, ExecuteAnswer::read, limits, more),
                    event -> {
                        for (final org.fuin.porelo.contracts.adapter.issues.BatchResult result :
                                event.value().results()) {
                            final BatchResult each = IssuesWire.batchResult(result);
                            final int at = arrived.size();
                            if (at >= batches.size()
                                    || !each.batch().equals(batches.get(at).id())) {
                                throw new BuildReaderException(
                                        "The adapter answered a result of no batch in its place");
                            }
                            arrived.add(scrubbed(each));
                        }
                        ended[0] = inPlace(event, event.value().continues());
                    });
            if (!ended[0] || arrived.size() != batches.size()) {
                throw new BuildReaderException("The adapter ended its results before the last");
            }
            return List.copyOf(arrived);
        } catch (ContractException ex) {
            unanswered(ex, arrived, batches);
            return arrived.isEmpty() ? executeRefused(ex, batches) : known(arrived, batches);
        } catch (RuntimeException ex) {
            // The rest of a stream left unread, or a late answer, would be taken for the next
            // call's answer.
            abandon();
            unanswered(ex, arrived, batches);
            return known(arrived, batches);
        }
    }

    /**
     * Uploads a file. A call that broke off is answered as {@link Failure.Unreachable} saying that
     * nothing was sent, or that the outcome is unknown once something may have been.
     */
    @Override
    public synchronized URI attach(
            final IssueRef issue, final Path file, final String name, final String contentType) {
        final AttachRequest request =
                new AttachRequest(
                        IssuesWire.access(access),
                        board.value(),
                        issue.value(),
                        file.toString(),
                        name,
                        contentType);
        final AtomicBoolean asked = new AtomicBoolean();
        try {
            return asking(
                    () -> {
                        final AttachAnswer answer =
                                transferred(
                                        true,
                                        (client, more) -> {
                                            asked.set(true);
                                            return client.stream(
                                                    Operation.ATTACH,
                                                    request,
                                                    AttachAnswer::read,
                                                    stream(mostRead),
                                                    more);
                                        },
                                        AttachAnswer::continues);
                        final @Nullable String url = answer.url();
                        if (url == null) {
                            throw new BuildReaderException("The adapter answered no address");
                        }
                        try {
                            return new URI(url);
                        } catch (URISyntaxException ex) {
                            throw new BuildReaderException("The adapter answered no address");
                        }
                    });
        } catch (BuildReaderException ex) {
            throw new TrackerException(
                    new Failure.Unreachable(
                            (asked.get()
                                            ? "Whether the file was attached is unknown: "
                                            : "The adapter was not reached, so nothing was sent: ")
                                    + ex.getMessage()));
        }
    }

    @Override
    public synchronized FetchedAttachment fetch(
            final IssueRef issue, final URI address, final Path into) {
        final FetchRequest request =
                new FetchRequest(
                        IssuesWire.access(access),
                        board.value(),
                        issue.value(),
                        address.toString(),
                        into.toString());
        return asking(
                () -> {
                    final FetchAnswer answer =
                            transferred(
                                    false,
                                    (client, more) ->
                                            client.stream(
                                                    Operation.FETCH,
                                                    request,
                                                    FetchAnswer::read,
                                                    stream(mostRead),
                                                    more),
                                    FetchAnswer::continues);
                    final @Nullable String contentType = answer.contentType();
                    final @Nullable Long size = answer.size();
                    if (contentType == null || size == null) {
                        throw new BuildReaderException(
                                "The adapter answered no type or size of what it fetched");
                    }
                    return new FetchedAttachment(answer.name(), contentType, size);
                });
    }

    /** Asks for one transfer, whose answers before the last say only that it goes on. */
    private <A extends WireRecord> A transferred(
            final boolean write, final Streaming<A> streaming, final Predicate<A> continues) {
        final List<A> last = new ArrayList<>();
        try {
            line.stream(
                    access.token(),
                    write,
                    streaming,
                    event -> {
                        if (inPlace(event, continues.test(event.value()))) {
                            last.add(event.value());
                        }
                    });
        } catch (ContractException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            abandon();
            throw ex;
        }
        if (last.isEmpty()) {
            throw new BuildReaderException("The adapter ended its replies before the last one");
        }
        return last.getFirst();
    }

    /** Refuses an answer whose {@code continues} contradicts its place, and tells if it ended. */
    private static boolean inPlace(final Event<?> event, final boolean continues) {
        if (!event.last() && !continues) {
            throw new BuildReaderException("The adapter answered after its last reply");
        }
        if (event.last() && continues) {
            throw new BuildReaderException("The adapter ended its replies before the last one");
        }
        return event.last();
    }

    /** Logs why the results of a write did not all arrive, the token never. */
    private void unanswered(
            final RuntimeException ex, final List<BatchResult> arrived, final List<Batch> batches) {
        final String name =
                ex instanceof ContractException error
                        ? error.error() + " " + error.parameters()
                        : ex.getClass().getName() + ": " + ex.getMessage();
        LOG.log(
                System.Logger.Level.WARNING,
                "issue tracker write: {0} of {1} batch result(s) arrived; the rest is answered"
                        + " from: {2}",
                arrived.size(),
                batches.size(),
                scrubbed(name));
    }

    /** The results that arrived, and every command of the batches after them unknown. */
    private static List<BatchResult> known(
            final List<BatchResult> arrived, final List<Batch> batches) {
        final List<BatchResult> results = new ArrayList<>(arrived);
        results.addAll(nothingKnown(batches.subList(arrived.size(), batches.size())));
        return results;
    }

    /** A result without the lent token in any failure it carries. */
    private BatchResult scrubbed(final BatchResult result) {
        return switch (result) {
            case BatchResult.Written written -> {
                final List<CommandResult> commands = new ArrayList<>();
                for (final CommandResult each : written.commands()) {
                    commands.add(
                            switch (each) {
                                case CommandResult.Partly partly ->
                                        new CommandResult.Partly(
                                                partly.command(), scrubbed(partly.why()));
                                case CommandResult.Failed failed ->
                                        new CommandResult.Failed(
                                                failed.command(), scrubbed(failed.why()));
                                case CommandResult.Unknown unknown ->
                                        new CommandResult.Unknown(
                                                unknown.command(),
                                                scrubbed(unknown.why()),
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
                    new BatchResult.NotWritten(not.batch(), not.command(), scrubbed(not.why()));
            case BatchResult.Conflict conflict -> conflict;
        };
    }

    /** Gives up the line whose replies can no longer be told apart; later calls fail loud. */
    private void abandon() {
        line.abandon();
    }

    @Override
    public void close() {
        line.abandon();
    }

    // ---------------------------------------------------------------- the reads

    private SchemaRequest schemaRequest() {
        return new SchemaRequest(IssuesWire.access(access), board.value());
    }

    private Object schema() {
        return IssuesWire.schema(
                line.call(access.token(), client -> client.schema(schemaRequest(), once()))
                        .schema());
    }

    private BoardContent wholeBoard(final Progress progress) {
        final WholeBoardRequest request =
                new WholeBoardRequest(IssuesWire.access(access), board.value());
        final List<Answered<WholeBoardAnswer>> answers =
                stream(
                        (client, more) ->
                                client.stream(
                                        Operation.WHOLE_BOARD,
                                        request,
                                        WholeBoardAnswer::read,
                                        stream(mostRead),
                                        more),
                        WholeBoardAnswer::continues,
                        new Counted<>(answer -> answer.issues().size(), answer -> answer.read()),
                        progress);
        final List<Issue> issues = new ArrayList<>();
        for (final Answered<WholeBoardAnswer> each : answers) {
            issues.addAll(IssuesWire.each(each.value().issues(), IssuesWire::issue));
        }
        return new BoardContent(issues, lastToken(answers.getLast().value().token()));
    }

    private BoardContent reload(final Progress progress) {
        final ReloadRequest request = new ReloadRequest(IssuesWire.access(access), board.value());
        final List<Answered<ReloadAnswer>> answers =
                stream(
                        (client, more) ->
                                client.stream(
                                        Operation.RELOAD,
                                        request,
                                        ReloadAnswer::read,
                                        stream(mostRead),
                                        more),
                        ReloadAnswer::continues,
                        new Counted<>(answer -> answer.issues().size(), answer -> answer.read()),
                        progress);
        final List<Issue> issues = new ArrayList<>();
        for (final Answered<ReloadAnswer> each : answers) {
            issues.addAll(IssuesWire.each(each.value().issues(), IssuesWire::issue));
        }
        return new BoardContent(issues, lastToken(answers.getLast().value().token()));
    }

    private UnlistedContent unlisted(final Progress progress) {
        final UnlistedRequest request =
                new UnlistedRequest(IssuesWire.access(access), board.value());
        final List<Answered<UnlistedAnswer>> answers =
                stream(
                        (client, more) ->
                                client.stream(
                                        Operation.UNLISTED,
                                        request,
                                        UnlistedAnswer::read,
                                        stream(mostRead),
                                        more),
                        UnlistedAnswer::continues,
                        new Counted<>(answer -> answer.issues().size(), answer -> answer.read()),
                        progress);
        final List<Issue> issues = new ArrayList<>();
        final Map<ScopeRef, Failure> failed = new LinkedHashMap<>();
        for (final Answered<UnlistedAnswer> each : answers) {
            issues.addAll(IssuesWire.each(each.value().issues(), IssuesWire::issue));
            failedOnce(each.value().failed(), failed);
        }
        noToken(answers, "unlisted");
        return new UnlistedContent(issues, failed);
    }

    /** Refuses a token in an answer to a read that has none, a caller would read on from it. */
    private static void noToken(final List<? extends Answered<?>> answers, final String read) {
        for (final Answered<?> each : answers) {
            if (each.sent().contains("token")) {
                throw new BuildReaderException("The adapter answered a token to a read of " + read);
            }
        }
    }

    /** Adds an answer's failed scopes, each scrubbed, refusing a scope answered failed twice. */
    private void failedOnce(
            final Map<String, org.fuin.porelo.contracts.adapter.issues.Failure> answered,
            final Map<ScopeRef, Failure> failed) {
        answered.forEach(
                (scope, why) -> {
                    final Failure said = scrubbed(IssuesWire.failure(why));
                    if (failed.put(IssuesWire.scope(scope), said) != null) {
                        throw new BuildReaderException("The adapter answered a scope failed twice");
                    }
                });
    }

    private IssueSet issues(final View.Issues view, final Progress progress) {
        final IssuesRequest request =
                new IssuesRequest(
                        IssuesWire.access(access),
                        board.value(),
                        IssuesWire.each(view.refs(), IssueRef::value),
                        IssuesWire.related(view.with()));
        final List<Answered<IssuesAnswer>> answers =
                stream(
                        (client, more) ->
                                client.stream(
                                        Operation.ISSUES,
                                        request,
                                        IssuesAnswer::read,
                                        stream(mostRead),
                                        more),
                        IssuesAnswer::continues,
                        new Counted<>(answer -> answer.issues().size(), answer -> answer.read()),
                        progress);
        final Map<IssueRef, Issue> issues = new LinkedHashMap<>();
        final List<IssueRef> missing = new ArrayList<>();
        for (final Answered<IssuesAnswer> each : answers) {
            for (final Asked asked : each.value().issues()) {
                if (issues.put(IssuesWire.reference(asked.asked()), IssuesWire.issue(asked.issue()))
                        != null) {
                    throw new BuildReaderException("The adapter answered an issue twice");
                }
            }
            missing.addAll(IssuesWire.each(each.value().missing(), IssuesWire::reference));
        }
        noToken(answers, "issues");
        return new IssueSet(issues, missing);
    }

    private Changes changedSince(final View.ChangedSince view, final Progress progress) {
        final ChangedSinceRequest request =
                new ChangedSinceRequest(
                        IssuesWire.access(access), board.value(), view.since().value());
        final List<Answered<ChangedSinceAnswer>> answers =
                stream(
                        (client, more) ->
                                client.stream(
                                        Operation.CHANGED_SINCE,
                                        request,
                                        ChangedSinceAnswer::read,
                                        stream(mostRead),
                                        more),
                        ChangedSinceAnswer::continues,
                        new Counted<>(answer -> answer.changed().size(), answer -> answer.read()),
                        progress);
        final List<Issue> changed = new ArrayList<>();
        final List<IssueRef> gone = new ArrayList<>();
        final Map<ScopeRef, Failure> failed = new LinkedHashMap<>();
        boolean whole = false;
        for (final Answered<ChangedSinceAnswer> each : answers) {
            changed.addAll(IssuesWire.each(each.value().changed(), IssuesWire::issue));
            gone.addAll(IssuesWire.each(each.value().gone(), IssuesWire::reference));
            whole |= each.value().whole();
            failedOnce(each.value().failed(), failed);
        }
        return new Changes(
                lastToken(answers.getLast().value().token()), changed, gone, whole, failed);
    }

    private List<Comment> comments(final View.Comments view) {
        final CommentsRequest request =
                new CommentsRequest(IssuesWire.access(access), board.value(), view.issue().value());
        final List<Answered<CommentsAnswer>> answers =
                stream(
                        (client, more) ->
                                client.stream(
                                        Operation.COMMENTS,
                                        request,
                                        CommentsAnswer::read,
                                        stream(mostRead),
                                        more),
                        CommentsAnswer::continues,
                        null,
                        Progress.NONE);
        final List<Comment> comments = new ArrayList<>();
        for (final Answered<CommentsAnswer> each : answers) {
            comments.addAll(IssuesWire.each(each.value().comments(), IssuesWire::comment));
        }
        noToken(answers.subList(0, answers.size() - 1), "comments");
        return comments;
    }

    private List<Label> labels(final View.Labels view) {
        final LabelsRequest request =
                new LabelsRequest(IssuesWire.access(access), board.value(), view.scope().value());
        final LabelsAnswer answer =
                line.call(access.token(), client -> client.labels(request, once()));
        return IssuesWire.each(answer.labels(), IssuesWire::label);
    }

    /**
     * What an answer says of the issues it carries.
     *
     * @param carried how many it holds
     * @param read how many it says were sent so far
     * @param <A> the answer
     */
    private record Counted<A>(ToIntFunction<A> carried, ToLongFunction<A> read) {}

    /**
     * Asks for a stream and gathers its answers, telling the progress and refusing an answer that
     * counts wrongly, follows the last or carries a token too early. A stream that broke off closes
     * the line; an error the adapter answered leaves it as it was.
     */
    private <A extends WireRecord> List<Answered<A>> stream(
            final Streaming<A> streaming,
            final Predicate<A> continues,
            final @Nullable Counted<A> counted,
            final Progress progress) {
        final List<Answered<A>> answers = new ArrayList<>();
        final long[] received = {0};
        final boolean[] ended = {false};
        try {
            line.stream(
                    access.token(),
                    false,
                    streaming,
                    event -> {
                        final A answer = event.value();
                        ended[0] = inPlace(event, continues.test(answer));
                        if (counted != null) {
                            received[0] += counted.carried().applyAsInt(answer);
                            if (counted.read().applyAsLong(answer) != received[0]) {
                                throw new BuildReaderException(
                                        "The adapter counted the issues it sent wrongly");
                            }
                            progress.read(Math.toIntExact(received[0]));
                        }
                        if (!event.last() && answer.toDocument().get("token") != null) {
                            throw new BuildReaderException(
                                    "The adapter answered a token before its last reply");
                        }
                        answers.add(event.answered());
                    });
        } catch (ContractException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            // The rest of a stream left unread would be taken for the next call's answer.
            abandon();
            throw ex;
        }
        if (!ended[0]) {
            throw new BuildReaderException("The adapter ended its replies before the last one");
        }
        return answers;
    }

    private static ChangeToken lastToken(final @Nullable String token) {
        if (token == null) {
            throw new BuildReaderException("The adapter answered no token with its last reply");
        }
        return IssuesWire.token(token);
    }

    // ---------------------------------------------------------------- the write

    /** No answer came: what became of each command is unknown. */
    private static List<BatchResult> nothingKnown(final List<Batch> batches) {
        final List<BatchResult> results = new ArrayList<>();
        for (final Batch batch : batches) {
            final List<CommandResult> commands = new ArrayList<>();
            for (final Command command : batch.commands()) {
                commands.add(new CommandResult.Unknown(command.id(), NO_ANSWER));
            }
            results.add(
                    new BatchResult.Written(batch.id(), commands, Map.of(), Map.of(), List.of()));
        }
        return results;
    }

    /**
     * An adapter's error to a call of Execute: one that says it refused the call before any write
     * is a result of every batch; one that says it failed leaves the outcome unknown; one that says
     * it does not serve the function is thrown, since nothing was asked.
     */
    private List<BatchResult> executeRefused(
            final ContractException ex, final List<Batch> batches) {
        if (ex.error().equals("Internal")) {
            return nothingKnown(batches);
        }
        if (ex.error().equals("InvalidParameter")) {
            final List<BatchResult> results = new ArrayList<>();
            for (final Batch batch : batches) {
                results.add(
                        new BatchResult.NotWritten(
                                batch.id(),
                                null,
                                new Failure.Invalid(
                                        null, "The adapter refused the shape of the call")));
            }
            return results;
        }
        if (refusal(ex) instanceof FunctionNotSupported notServed) {
            // Refused before anything was asked of the tracker.
            throw notServed;
        }
        // Any other error may come after the tracker wrote.
        return nothingKnown(batches);
    }

    // ---------------------------------------------------------------- errors

    /** Runs a read, making of what the adapter answers or fails with what a caller expects. */
    private <T> T asking(final Supplier<T> call) {
        try {
            return call.get();
        } catch (TrackerException | FunctionNotSupported ex) {
            throw ex;
        } catch (ContractException ex) {
            throw refusal(ex);
        } catch (BuildReaderException ex) {
            // Without the cause, which may hold the token.
            throw new BuildReaderException(scrubbed(ex.getMessage()));
        }
    }

    /** What an error the adapter answered is thrown as. */
    private RuntimeException refusal(final ContractException ex) {
        final String name = ex.error();
        final Map<String, @Nullable Object> said = ex.parameters();
        if (name.equals("NotSupported") && said.get("function") instanceof String function) {
            return new FunctionNotSupported(scrubbed(function));
        }
        try {
            final @Nullable Failure failure = IssuesWire.failure(name, said);
            if (failure != null) {
                return new TrackerException(scrubbed(failure));
            }
        } catch (BuildReaderException malformed) {
            return new BuildReaderException(
                    "The adapter answered "
                            + name
                            + " out of its shape: "
                            + scrubbed(malformed.getMessage()));
        }
        return new BuildReaderException("The adapter failed: " + scrubbed(name + " " + said));
    }

    private Failure scrubbed(final Failure failure) {
        return IssuesWire.scrubbed(failure, access.token());
    }

    /** A text of the adapter's without the token, cut to a length a log takes. */
    private String scrubbed(final @Nullable String text) {
        final String said = IssuesProtocol.scrubbed(String.valueOf(text), access.token());
        return said.length() > MESSAGE_LENGTH ? said.substring(0, MESSAGE_LENGTH) : said;
    }
}
