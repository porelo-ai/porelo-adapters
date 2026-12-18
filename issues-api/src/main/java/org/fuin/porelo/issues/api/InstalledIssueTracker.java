package org.fuin.porelo.issues.api;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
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
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkTimeoutException;
import org.jspecify.annotations.Nullable;

/**
 * The client side of {@code org.fuin.porelo.Issues1}: one board of one tracker, reached through an
 * adapter's connection with the access lent for it. Each call sends the access and the board; the
 * token is in the call's parameters alone and in no message this class builds. A read is asked with
 * varlink {@code more} and its replies are gathered into the one answer, in order, with {@link
 * Progress} told as they arrive. A failure of a read arrives as the {@link TrackerException} of the
 * same {@link Failure}.
 *
 * <p>A batch is sent once, and its results arrive with varlink {@code more}. When a batch's result
 * did not arrive, because the call timed out, the connection broke with the request out, the
 * adapter failed or answered out of the interface's shape, nothing says what was written: every
 * command of that batch is then {@link CommandResult.Unknown}, and the caller reads before it
 * writes again; {@code execute} never throws once the call is sent. A read's reply that is no
 * answer of the interface is the adapter's fault, refused as {@link BuildReaderException}. A
 * connection whose replies can no longer be told apart is closed.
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

    private static final String IFACE = IssuesContract.ISSUES.varlinkInterface();

    private static final System.Logger LOG =
            System.getLogger(InstalledIssueTracker.class.getName());

    /** What a message of an adapter is cut to, so that an answer cannot flood a log. */
    private static final int MESSAGE_LENGTH = 500;

    /**
     * The most replies one call takes: a whole board of the largest size the planner keeps is far
     * fewer pages, and a call of the longest a tracker takes is far fewer replies of nothing new.
     * With the 4 MiB a varlink message holds, it bounds what one answer takes in memory.
     */
    static final int MOST_REPLIES = 1024;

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

    private final Duration eachReply;

    private final Duration mostRead;

    private final Duration hangs;

    /**
     * Reaches a board with the default time for each reply.
     *
     * @param client the connection to the adapter, which serves {@code org.fuin.porelo.Issues1}
     * @param access where the tracker is and the token lent
     * @param board the board
     */
    public InstalledIssueTracker(
            final VarlinkClient client, final Access access, final BoardRef board) {
        this(client, access, board, VarlinkClient.DEFAULT_DEADLINE);
    }

    /**
     * Reaches a board.
     *
     * @param client the connection to the adapter, which serves {@code org.fuin.porelo.Issues1}
     * @param access where the tracker is and the token lent
     * @param board the board
     * @param eachReply how long the adapter may take for each reply
     */
    public InstalledIssueTracker(
            final VarlinkClient client,
            final Access access,
            final BoardRef board,
            final Duration eachReply) {
        this(connection(client), access, board, eachReply, MOST_READ, HANGS, MOST_REPLIES);
    }

    /**
     * Reaches a board over the adapter's line.
     *
     * @param line how a call reaches the adapter
     * @param access where the tracker is and the token lent
     * @param board the board
     * @param eachReply how long the adapter may take for each reply
     * @param mostRead how long a read may take in all
     * @param hangs what a write is given beyond its own time
     * @param mostReplies the most replies one call takes
     */
    InstalledIssueTracker(
            final Line line,
            final Access access,
            final BoardRef board,
            final Duration eachReply,
            final Duration mostRead,
            final Duration hangs,
            final int mostReplies) {
        this.line = line;
        this.access = access;
        this.board = board;
        this.eachReply = eachReply;
        this.mostRead = mostRead;
        this.hangs = hangs;
        this.mostReplies = mostReplies;
    }

    /**
     * The adapter's line: how a call reaches it. Errors the adapter answers are thrown as the
     * {@link VarlinkException} of their name; a call that broke off or took too long throws any
     * other runtime exception.
     */
    interface Line {

        /**
         * Asks once and answers the one reply.
         *
         * @param method the fully qualified method
         * @param parameters its parameters
         * @param token the token lent, which no message may hold
         * @param write whether the call may write
         * @return the reply
         */
        Map<String, Object> call(
                String method, Map<String, Object> parameters, String token, boolean write);

        /**
         * Asks with {@code more} and hands each reply on, in order.
         *
         * @param method the fully qualified method
         * @param parameters its parameters
         * @param token the token lent, which no message may hold
         * @param write whether the call may write
         * @param eachReply how long the adapter may take for each reply
         * @param total how long all replies together may take, looked at with each reply
         * @param mostReplies the most replies taken
         * @param each takes each reply; what it throws ends the call
         */
        void callMore(
                String method,
                Map<String, Object> parameters,
                String token,
                boolean write,
                Duration eachReply,
                Duration total,
                int mostReplies,
                Consumer<Map<String, Object>> each);

        /** Gives up the line whose replies can no longer be told apart; never throws. */
        void abandon();
    }

    /**
     * A line over one connection, which closes with it.
     *
     * @param client the connection
     * @return the line
     */
    static Line connection(final VarlinkClient client) {
        return new Line() {
            @Override
            public Map<String, Object> call(
                    final String method,
                    final Map<String, Object> parameters,
                    final String token,
                    final boolean write) {
                return client.call(method, parameters);
            }

            @Override
            public void callMore(
                    final String method,
                    final Map<String, Object> parameters,
                    final String token,
                    final boolean write,
                    final Duration eachReply,
                    final Duration total,
                    final int mostReplies,
                    final Consumer<Map<String, Object>> each) {
                final long end = System.nanoTime() + total.toNanos();
                final int[] taken = {0};
                client.callMore(
                        method,
                        parameters,
                        reply -> {
                            if (++taken[0] > mostReplies) {
                                throw new BuildReaderException(
                                        "The adapter answered more than "
                                                + mostReplies
                                                + " replies");
                            }
                            if (System.nanoTime() - end > 0) {
                                throw new BuildReaderException(
                                        "The adapter's answer took longer than "
                                                + total.toSeconds()
                                                + " seconds");
                            }
                            each.accept(reply);
                            return true;
                        },
                        eachReply);
            }

            @Override
            public void abandon() {
                try {
                    client.close();
                } catch (IOException | RuntimeException ignored) {
                    // Already broken: the call's own outcome is what the caller needs.
                }
            }
        };
    }

    @Override
    public synchronized <R> R read(final View<R> view, final Progress progress) {
        final Object answer =
                asking(
                        () ->
                                switch (view) {
                                    case View.BoardSchema schema -> schema();
                                    case View.WholeBoard whole ->
                                            wholeBoard("WholeBoard", progress);
                                    case View.Reload reload -> wholeBoard("Reload", progress);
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
        final Map<String, Object> parameters = parameters();
        parameters.put("withinMillis", IssuesWire.withinMillis(within));
        final List<Object> sent = new ArrayList<>();
        for (final Batch each : batches) {
            sent.add(IssuesWire.batch(each));
        }
        parameters.put("batches", sent);
        final List<BatchResult> arrived = new ArrayList<>();
        final boolean[] ended = {false};
        try {
            line.callMore(
                    IFACE + ".Execute",
                    parameters,
                    access.token(),
                    true,
                    eachReply,
                    within.plus(hangs),
                    mostReplies,
                    reply -> {
                        if (ended[0]) {
                            throw new BuildReaderException(
                                    "The adapter answered after its last reply");
                        }
                        for (final BatchResult each :
                                IssuesWire.each(reply, "results", IssuesWire::batchResult)) {
                            final int at = arrived.size();
                            if (at >= batches.size()
                                    || !each.batch().equals(batches.get(at).id())) {
                                throw new BuildReaderException(
                                        "The adapter answered a result of no batch in its place");
                            }
                            arrived.add(scrubbed(each));
                        }
                        ended[0] = !IssuesWire.flag(reply, "continues");
                    });
            if (!ended[0] || arrived.size() != batches.size()) {
                throw new BuildReaderException("The adapter ended its results before the last");
            }
            return List.copyOf(arrived);
        } catch (VarlinkTimeoutException ex) {
            // A late reply would be read as the answer of the next call.
            abandon();
            unanswered(ex, arrived, batches);
            return known(arrived, batches);
        } catch (VarlinkException ex) {
            unanswered(ex, arrived, batches);
            return arrived.isEmpty() ? executeRefused(ex, batches) : known(arrived, batches);
        } catch (RuntimeException ex) {
            // The rest of a stream left unread would be taken for the next call's answer.
            abandon();
            unanswered(ex, arrived, batches);
            return known(arrived, batches);
        }
    }

    /** Logs why the results of a write did not all arrive, the token never. */
    private void unanswered(
            final RuntimeException ex, final List<BatchResult> arrived, final List<Batch> batches) {
        final String name =
                ex instanceof VarlinkException varlink && varlink.getErrorName() != null
                        ? varlink.getErrorName() + " " + varlink.getParameters()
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

    private Map<String, Object> parameters() {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("access", IssuesWire.access(access));
        parameters.put("board", board.value());
        return parameters;
    }

    private Object schema() {
        final Map<String, Object> answer =
                line.call(IFACE + ".Schema", parameters(), access.token(), false);
        return IssuesWire.schema(IssuesWire.member(answer, "schema"));
    }

    private BoardContent wholeBoard(final String method, final Progress progress) {
        final List<Map<String, Object>> replies = stream(method, parameters(), "issues", progress);
        final List<Issue> issues = new ArrayList<>();
        for (final Map<String, Object> reply : replies) {
            issues.addAll(IssuesWire.issues(reply, "issues"));
        }
        return new BoardContent(issues, lastToken(replies));
    }

    private UnlistedContent unlisted(final Progress progress) {
        final List<Map<String, Object>> replies =
                stream("Unlisted", parameters(), "issues", progress);
        final List<Issue> issues = new ArrayList<>();
        final Map<ScopeRef, Failure> failed = new LinkedHashMap<>();
        for (final Map<String, Object> reply : replies) {
            issues.addAll(IssuesWire.issues(reply, "issues"));
            failedOnce(reply, failed);
        }
        for (final Map<String, Object> reply : replies) {
            if (reply.containsKey("token")) {
                throw new BuildReaderException(
                        "The adapter answered a token to a read of unlisted");
            }
        }
        return new UnlistedContent(issues, failed);
    }

    /** Adds a reply's failed scopes, each scrubbed, refusing a scope answered failed twice. */
    private void failedOnce(final Map<String, Object> reply, final Map<ScopeRef, Failure> failed) {
        for (final Map.Entry<ScopeRef, Failure> each :
                IssuesWire.failed(reply, "failed").entrySet()) {
            if (failed.put(each.getKey(), scrubbed(each.getValue())) != null) {
                throw new BuildReaderException("The adapter answered a scope failed twice");
            }
        }
    }

    private IssueSet issues(final View.Issues view, final Progress progress) {
        final Map<String, Object> parameters = parameters();
        final List<Object> refs = new ArrayList<>();
        for (final IssueRef each : view.refs()) {
            refs.add(each.value());
        }
        parameters.put("refs", refs);
        parameters.put("related", IssuesWire.related(view.with()));
        final List<Map<String, Object>> replies = stream("Issues", parameters, "issues", progress);
        final Map<IssueRef, Issue> issues = new LinkedHashMap<>();
        final List<IssueRef> missing = new ArrayList<>();
        for (final Map<String, Object> reply : replies) {
            for (final Object each : IssuesWire.list(reply, "issues")) {
                final Map.Entry<IssueRef, Issue> asked = IssuesWire.asked(each);
                if (issues.put(asked.getKey(), asked.getValue()) != null) {
                    throw new BuildReaderException("The adapter answered an issue twice");
                }
            }
            missing.addAll(IssuesWire.references(reply, "missing"));
        }
        for (final Map<String, Object> reply : replies) {
            if (reply.containsKey("token")) {
                throw new BuildReaderException("The adapter answered a token to a read of issues");
            }
        }
        return new IssueSet(issues, missing);
    }

    private Changes changedSince(final View.ChangedSince view, final Progress progress) {
        final Map<String, Object> parameters = parameters();
        parameters.put("since", view.since().value());
        final List<Map<String, Object>> replies =
                stream("ChangedSince", parameters, "changed", progress);
        final List<Issue> changed = new ArrayList<>();
        final List<IssueRef> gone = new ArrayList<>();
        final Map<ScopeRef, Failure> failed = new LinkedHashMap<>();
        boolean whole = false;
        for (final Map<String, Object> reply : replies) {
            changed.addAll(IssuesWire.issues(reply, "changed"));
            gone.addAll(IssuesWire.references(reply, "gone"));
            whole |= IssuesWire.flag(reply, "whole");
            failedOnce(reply, failed);
        }
        return new Changes(lastToken(replies), changed, gone, whole, failed);
    }

    private List<Comment> comments(final View.Comments view) {
        final Map<String, Object> parameters = parameters();
        parameters.put("issue", view.issue().value());
        final List<Map<String, Object>> replies =
                stream("Comments", parameters, null, Progress.NONE);
        final List<Comment> comments = new ArrayList<>();
        for (final Map<String, Object> reply : replies) {
            comments.addAll(IssuesWire.each(reply, "comments", IssuesWire::comment));
        }
        return comments;
    }

    private List<Label> labels(final View.Labels view) {
        final Map<String, Object> parameters = parameters();
        parameters.put("scope", view.scope().value());
        final Map<String, Object> answer =
                line.call(IFACE + ".Labels", parameters, access.token(), false);
        return IssuesWire.each(answer, "labels", IssuesWire::label);
    }

    /**
     * Asks with {@code more} and checks the replies as they come: each says whether another
     * follows, none comes after the last, and the count of issues sent so far is the count of those
     * received.
     *
     * @param counted the list whose entries {@code read} counts, or null where the answer has none
     */
    private List<Map<String, Object>> stream(
            final String method,
            final Map<String, Object> parameters,
            final @Nullable String counted,
            final Progress progress) {
        final List<Map<String, Object>> replies = new ArrayList<>();
        final long[] received = {0};
        try {
            more(method, parameters, counted, progress, replies, received);
        } catch (RuntimeException ex) {
            if (!(ex instanceof VarlinkException named)
                    || named instanceof VarlinkTimeoutException
                    || named.getErrorName() == null) {
                // The rest of a stream left unread would be taken for the next call's answer.
                abandon();
            }
            throw ex;
        }
        if (replies.isEmpty() || IssuesWire.flag(replies.getLast(), "continues")) {
            throw new BuildReaderException("The adapter ended its replies before the last one");
        }
        return replies;
    }

    private void more(
            final String method,
            final Map<String, Object> parameters,
            final @Nullable String counted,
            final Progress progress,
            final List<Map<String, Object>> replies,
            final long[] received) {
        line.callMore(
                IFACE + "." + method,
                parameters,
                access.token(),
                false,
                eachReply,
                mostRead,
                mostReplies,
                reply -> {
                    if (!replies.isEmpty() && !IssuesWire.flag(replies.getLast(), "continues")) {
                        throw new BuildReaderException("The adapter answered after its last reply");
                    }
                    final boolean continues = IssuesWire.flag(reply, "continues");
                    if (counted != null) {
                        received[0] += IssuesWire.list(reply, counted).size();
                        if (IssuesWire.whole(reply, "read") != received[0]) {
                            throw new BuildReaderException(
                                    "The adapter counted the issues it sent wrongly");
                        }
                        progress.read(Math.toIntExact(received[0]));
                    }
                    if (continues && reply.get("token") != null) {
                        throw new BuildReaderException(
                                "The adapter answered a token before its last reply");
                    }
                    replies.add(reply);
                });
    }

    private static ChangeToken lastToken(final List<Map<String, Object>> replies) {
        final @Nullable String token = IssuesWire.optionalText(replies.getLast(), "token");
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
    private List<BatchResult> executeRefused(final VarlinkException ex, final List<Batch> batches) {
        final @Nullable String name = ex.getErrorName();
        if (name == null || name.equals(IFACE + ".Internal")) {
            return nothingKnown(batches);
        }
        if (name.equals("org.varlink.service.InvalidParameter")) {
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
        } catch (VarlinkTimeoutException ex) {
            throw new BuildReaderException(
                    "The adapter did not answer within " + eachReply.toSeconds() + " seconds");
        } catch (VarlinkException ex) {
            throw refusal(ex);
        } catch (BuildReaderException ex) {
            throw new BuildReaderException(scrubbed(ex.getMessage()));
        }
    }

    /** What an error the adapter answered is thrown as. */
    private RuntimeException refusal(final VarlinkException ex) {
        final @Nullable String name = ex.getErrorName();
        if (name == null) {
            return new BuildReaderException("The adapter failed: " + scrubbed(ex.getMessage()));
        }
        final Map<String, Object> said = ex.getParameters() == null ? Map.of() : ex.getParameters();
        if (name.startsWith(IFACE + ".")) {
            final String shortName = name.substring(IFACE.length() + 1);
            if (shortName.equals("NotSupported")
                    && said.get("function") instanceof String function) {
                return new FunctionNotSupported(scrubbed(function));
            }
            try {
                final @Nullable Failure failure = IssuesWire.failure(shortName, said);
                if (failure != null) {
                    return new TrackerException(scrubbed(failure));
                }
            } catch (BuildReaderException malformed) {
                return new BuildReaderException(
                        "The adapter answered "
                                + shortName
                                + " out of its shape: "
                                + scrubbed(malformed.getMessage()));
            }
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
