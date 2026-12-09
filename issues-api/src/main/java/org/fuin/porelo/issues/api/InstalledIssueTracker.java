package org.fuin.porelo.issues.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * The client side of {@code org.fuin.porelo.Issues2}: one board of one tracker, reached through an
 * adapter's connection with the access lent for it. Each call sends the access and the board; the
 * token is in the call's parameters alone and in no message this class builds. A read is asked with
 * varlink {@code more} and its replies are gathered into the one answer, in order, with {@link
 * Progress} told as they arrive. A failure of a read arrives as the {@link TrackerException} of the
 * same {@link Failure}.
 *
 * <p>A batch is sent once. When no answer came, because the call timed out, the connection broke
 * with the request out or the adapter failed, nothing says what was written: every command of every
 * batch is then {@link CommandResult.Unknown}, and the caller reads before it writes again. A reply
 * that is no answer of the interface is the adapter's fault, refused as {@link
 * BuildReaderException}.
 *
 * <p>The connection is the caller's to open; it is closed with this tracker.
 */
public final class InstalledIssueTracker implements IssueTracker, AutoCloseable {

    private static final String IFACE = IssuesContract.ISSUES2.varlinkInterface();

    /** What a message of an adapter is cut to, so that an answer cannot flood a log. */
    private static final int MESSAGE_LENGTH = 500;

    private final VarlinkClient client;

    private final Access access;

    private final BoardRef board;

    private final Duration eachReply;

    /**
     * Reaches a board with the default time for each reply.
     *
     * @param client the connection to the adapter, which serves {@code org.fuin.porelo.Issues2}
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
     * @param client the connection to the adapter, which serves {@code org.fuin.porelo.Issues2}
     * @param access where the tracker is and the token lent
     * @param board the board
     * @param eachReply how long the adapter may take for each reply
     */
    public InstalledIssueTracker(
            final VarlinkClient client,
            final Access access,
            final BoardRef board,
            final Duration eachReply) {
        this.client = client;
        this.access = access;
        this.board = board;
        this.eachReply = eachReply;
    }

    @Override
    public <R> R read(final View<R> view, final Progress progress) {
        final Object answer =
                asking(
                        () ->
                                switch (view) {
                                    case View.BoardSchema schema -> schema();
                                    case View.WholeBoard whole -> wholeBoard(progress);
                                    case View.Unlisted unlisted -> unlisted(unlisted, progress);
                                    case View.Issues issues -> issues(issues, progress);
                                    case View.ChangedSince since -> changedSince(since, progress);
                                    case View.Comments comments -> comments(comments);
                                    case View.Labels labels -> labels(labels);
                                });
        @SuppressWarnings("unchecked")
        final R typed = (R) answer;
        return typed;
    }

    @Override
    public List<BatchResult> execute(final List<Batch> batches) {
        final Map<String, Object> parameters = parameters();
        final List<Object> sent = new ArrayList<>();
        for (final Batch each : batches) {
            sent.add(Issues2Wire.batch(each));
        }
        parameters.put("batches", sent);
        try {
            final Map<String, Object> answer = client.call(IFACE + ".Execute", parameters);
            return results(answer, batches);
        } catch (VarlinkTimeoutException ex) {
            return nothingKnown(batches);
        } catch (VarlinkException ex) {
            return executeRefused(ex, batches);
        } catch (BuildReaderException ex) {
            throw new BuildReaderException(scrubbed(ex.getMessage()));
        }
    }

    @Override
    public void close() {
        try {
            client.close();
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    // ---------------------------------------------------------------- the reads

    private Map<String, Object> parameters() {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("access", Issues2Wire.access(access));
        parameters.put("board", board.value());
        return parameters;
    }

    private Object schema() {
        final Map<String, Object> answer = client.call(IFACE + ".Schema", parameters());
        return Issues2Wire.schema(Issues2Wire.member(answer, "schema"));
    }

    private BoardContent wholeBoard(final Progress progress) {
        final List<Map<String, Object>> replies =
                stream("WholeBoard", parameters(), "issues", progress);
        final List<Issue> issues = new ArrayList<>();
        for (final Map<String, Object> reply : replies) {
            issues.addAll(Issues2Wire.issues(reply, "issues"));
        }
        return new BoardContent(issues, lastToken(replies));
    }

    private UnlistedContent unlisted(final View.Unlisted view, final Progress progress) {
        final Map<String, Object> parameters = parameters();
        if (view.since() != null) {
            parameters.put("since", view.since().value());
        }
        final List<Map<String, Object>> replies =
                stream("Unlisted", parameters, "changed", progress);
        final List<Issue> changed = new ArrayList<>();
        final List<IssueRef> gone = new ArrayList<>();
        final Map<ScopeRef, Failure> failed = new LinkedHashMap<>();
        boolean whole = false;
        for (final Map<String, Object> reply : replies) {
            changed.addAll(Issues2Wire.issues(reply, "changed"));
            gone.addAll(Issues2Wire.references(reply, "gone"));
            whole |= Issues2Wire.flag(reply, "whole");
            for (final Map.Entry<ScopeRef, Failure> each :
                    Issues2Wire.failed(reply, "failed").entrySet()) {
                if (failed.put(each.getKey(), scrubbed(each.getValue())) != null) {
                    throw new BuildReaderException("The adapter answered a scope failed twice");
                }
            }
        }
        return new UnlistedContent(lastToken(replies), changed, gone, whole, failed);
    }

    private IssueSet issues(final View.Issues view, final Progress progress) {
        final Map<String, Object> parameters = parameters();
        final List<Object> refs = new ArrayList<>();
        for (final IssueRef each : view.refs()) {
            refs.add(each.value());
        }
        parameters.put("refs", refs);
        parameters.put("related", Issues2Wire.related(view.with()));
        final List<Map<String, Object>> replies = stream("Issues", parameters, "issues", progress);
        final Map<IssueRef, Issue> issues = new LinkedHashMap<>();
        final List<IssueRef> missing = new ArrayList<>();
        for (final Map<String, Object> reply : replies) {
            for (final Object each : Issues2Wire.list(reply, "issues")) {
                final Map.Entry<IssueRef, Issue> asked = Issues2Wire.asked(each);
                if (issues.put(asked.getKey(), asked.getValue()) != null) {
                    throw new BuildReaderException("The adapter answered an issue twice");
                }
            }
            missing.addAll(Issues2Wire.references(reply, "missing"));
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
        boolean whole = false;
        for (final Map<String, Object> reply : replies) {
            changed.addAll(Issues2Wire.issues(reply, "changed"));
            gone.addAll(Issues2Wire.references(reply, "gone"));
            whole |= Issues2Wire.flag(reply, "whole");
        }
        return new Changes(lastToken(replies), changed, gone, whole);
    }

    private List<Comment> comments(final View.Comments view) {
        final Map<String, Object> parameters = parameters();
        parameters.put("issue", view.issue().value());
        final List<Map<String, Object>> replies =
                stream("Comments", parameters, null, Progress.NONE);
        final List<Comment> comments = new ArrayList<>();
        for (final Map<String, Object> reply : replies) {
            comments.addAll(Issues2Wire.each(reply, "comments", Issues2Wire::comment));
        }
        return comments;
    }

    private List<Label> labels(final View.Labels view) {
        final Map<String, Object> parameters = parameters();
        parameters.put("scope", view.scope().value());
        final Map<String, Object> answer = client.call(IFACE + ".Labels", parameters);
        return Issues2Wire.each(answer, "labels", Issues2Wire::label);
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
        client.callMore(
                IFACE + "." + method,
                parameters,
                reply -> {
                    if (!replies.isEmpty() && !Issues2Wire.flag(replies.getLast(), "continues")) {
                        throw new BuildReaderException("The adapter answered after its last reply");
                    }
                    final boolean continues = Issues2Wire.flag(reply, "continues");
                    if (counted != null) {
                        received[0] += Issues2Wire.list(reply, counted).size();
                        if (Issues2Wire.whole(reply, "read") != received[0]) {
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
                    return true;
                },
                eachReply);
        if (replies.isEmpty() || Issues2Wire.flag(replies.getLast(), "continues")) {
            throw new BuildReaderException("The adapter ended its replies before the last one");
        }
        return replies;
    }

    private static ChangeToken lastToken(final List<Map<String, Object>> replies) {
        final @Nullable String token = Issues2Wire.optionalText(replies.getLast(), "token");
        if (token == null) {
            throw new BuildReaderException("The adapter answered no token with its last reply");
        }
        return Issues2Wire.token(token);
    }

    // ---------------------------------------------------------------- the write

    private List<BatchResult> results(final Map<String, Object> answer, final List<Batch> batches) {
        final List<BatchResult> results =
                Issues2Wire.each(answer, "results", Issues2Wire::batchResult);
        if (results.size() != batches.size()) {
            throw new BuildReaderException(
                    "The adapter answered another number of results than batches sent");
        }
        for (int at = 0; at < results.size(); at++) {
            if (!results.get(at).batch().equals(batches.get(at).id())) {
                throw new BuildReaderException(
                        "The adapter answered the results in another order than the batches");
            }
        }
        return List.copyOf(results);
    }

    /** No answer came: what became of each command is unknown. */
    private static List<BatchResult> nothingKnown(final List<Batch> batches) {
        final List<BatchResult> results = new ArrayList<>();
        for (final Batch batch : batches) {
            final List<CommandResult> commands = new ArrayList<>();
            for (final Command command : batch.commands()) {
                commands.add(new CommandResult.Unknown(command.id()));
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
        throw refusal(ex);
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
                final @Nullable Failure failure = Issues2Wire.failure(shortName, said);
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
        return Issues2Wire.scrubbed(failure, access.token());
    }

    /** A text of the adapter's without the token, cut to a length a log takes. */
    private String scrubbed(final @Nullable String text) {
        final String said = IssuesProtocol.scrubbed(String.valueOf(text), access.token());
        return said.length() > MESSAGE_LENGTH ? said.substring(0, MESSAGE_LENGTH) : said;
    }
}
