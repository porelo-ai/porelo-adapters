package org.fuin.porelo.issues.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ExtraService;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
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
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.fuin.porelo.wire.varlink.VarlinkServer.Replies;
import org.jspecify.annotations.Nullable;

/**
 * The commands-and-views issues service, {@code org.fuin.porelo.Issues2}, as an adapter built on
 * porelo-build-api serves it beside Porelo's own: given to {@code BuildMain.run} or {@code
 * BuildServer}, it holds the describe to {@link IssuesContract#ISSUES2} and answers the methods
 * from the tracker its source opens for each call, since the board and the token come with every
 * call and the adapter keeps neither.
 *
 * <p>A read is answered with varlink {@code more}: each reply holds under 1 MiB of JSON, {@code
 * continues} says whether another follows, {@code read} counts the issues sent so far and {@code
 * token} comes with the last reply alone. A call that did not ask for {@code more} is answered in
 * one reply. A {@link TrackerException} answers the interface's error of its failure's case, with
 * the lent token taken out of every text. A batch is answered with its results always; what an
 * adapter that fails is not, since nothing says what was written, answers {@code Internal}.
 */
public final class Issues2Service implements ExtraService {

    private static final String IFACE = IssuesContract.ISSUES2.varlinkInterface();

    /** The room a reply leaves for its envelope and for the members that are no list entries. */
    private static final int HEADROOM = 64 * 1024;

    /** What the entries of one reply may add up to. */
    static final int REPLY_BUDGET = IssuesProtocol.MAX_TEXT_BYTES - HEADROOM;

    private final BiFunction<Access, BoardRef, IssueTracker> trackers;

    /**
     * Serves the trackers a source opens.
     *
     * @param trackers opens the tracker of one board for the access one call lends; nothing is sent
     *     to the tracker yet
     */
    public Issues2Service(final BiFunction<Access, BoardRef, IssueTracker> trackers) {
        this.trackers = Objects.requireNonNull(trackers, "trackers");
    }

    /**
     * Serves the trackers an {@link IssueTrackers} opens.
     *
     * @param trackers the kind of tracker this adapter is for
     * @return the service
     */
    public static Issues2Service of(final IssueTrackers trackers) {
        Objects.requireNonNull(trackers, "trackers");
        return new Issues2Service(trackers::open);
    }

    /**
     * Returns the version 2 issues contract.
     *
     * @return {@link IssuesContract#ISSUES2}
     */
    @Override
    public ServiceContract contract() {
        return IssuesContract.ISSUES2;
    }

    /**
     * Returns the IDL of {@code org.fuin.porelo.Issues2}, as this jar carries it.
     *
     * @return the IDL text
     */
    @Override
    public String idl() {
        return IssuesContract.idl2();
    }

    /**
     * Registers the methods of {@code org.fuin.porelo.Issues2}, each answering {@code NotSupported}
     * for a function the describe leaves out.
     *
     * @param server the adapter's server
     * @param description the adapter's checked describe
     */
    @Override
    public void register(final VarlinkServer server, final AdapterDescription description) {
        server.serving(IFACE, IssuesContract.idl2());
        serve(server, description, "Schema", "read", this::schema);
        serve(server, description, "WholeBoard", "read", this::wholeBoard);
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
                (parameters, replies) -> {
                    if (!description.serves(IssuesContract.ISSUES2.name(), function)) {
                        throw new VarlinkException(
                                IssuesContract.ISSUES2.method(FunctionNotSupported.ERROR),
                                Map.of("function", function));
                    }
                    final Access access =
                            shaped("access", () -> Issues2Wire.access(parameters.get("access")));
                    final BoardRef board =
                            shaped("board", () -> Issues2Wire.board(parameters.get("board")));
                    try {
                        handler.answer(() -> trackers.apply(access, board), parameters, replies);
                    } catch (VarlinkException | IOException passed) {
                        throw passed;
                    } catch (UncheckedIOException ex) {
                        throw ex.getCause();
                    } catch (TrackerException ex) {
                        throw error(Issues2Wire.scrubbed(ex.failure(), access.token()));
                    } catch (RuntimeException ex) {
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
                Map.of("schema", Issues2Wire.schema(tracker.get().read(new View.BoardSchema()))));
    }

    private void wholeBoard(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final BoardContent content = tracker.get().read(new View.WholeBoard());
        final Pager pager = new Pager(replies, List.of("issues"), "issues", Map.of());
        for (final Issue each : content.issues()) {
            pager.add("issues", Issues2Wire.issue(each));
        }
        pager.last(Map.of("token", changeToken(content.token().value())));
    }

    private void unlisted(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final @Nullable ChangeToken since =
                shaped("since", () -> optionalToken(parameters, "since"));
        final UnlistedContent content = tracker.get().read(new View.Unlisted(since));
        final Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("whole", Boolean.FALSE);
        defaults.put("failed", Map.of());
        final Pager pager = new Pager(replies, List.of("changed", "gone"), "changed", defaults);
        for (final Issue each : content.changed()) {
            pager.add("changed", Issues2Wire.issue(each));
        }
        for (final IssueRef each : content.gone()) {
            pager.add("gone", each.value());
        }
        final Map<String, Object> last = new LinkedHashMap<>();
        last.put("whole", Boolean.valueOf(content.whole()));
        last.put("failed", Issues2Wire.failed(content.failed()));
        last.put("token", changeToken(content.token().value()));
        pager.last(last);
    }

    private void issues(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final List<IssueRef> refs =
                shaped("refs", () -> Issues2Wire.references(parameters, "refs"));
        final var related = shaped("related", () -> Issues2Wire.related(parameters));
        final IssueSet set = tracker.get().read(new View.Issues(refs, related));
        final Pager pager = new Pager(replies, List.of("issues", "missing"), "issues", Map.of());
        // The asked ones in the order asked, then what else came with them, in a fixed order.
        final Set<IssueRef> sent = new HashSet<>();
        for (final IssueRef ask : refs) {
            final @Nullable Issue issue = set.issues().get(ask);
            if (issue != null && sent.add(ask)) {
                pager.add("issues", Issues2Wire.asked(ask, issue));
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
            pager.add("issues", Issues2Wire.asked(entry.getKey(), entry.getValue()));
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
        final Changes changes = tracker.get().read(new View.ChangedSince(since));
        final Map<String, Object> defaults = new LinkedHashMap<>();
        defaults.put("whole", Boolean.FALSE);
        final Pager pager = new Pager(replies, List.of("changed", "gone"), "changed", defaults);
        for (final Issue each : changes.changed()) {
            pager.add("changed", Issues2Wire.issue(each));
        }
        for (final IssueRef each : changes.gone()) {
            pager.add("gone", each.value());
        }
        final Map<String, Object> last = new LinkedHashMap<>();
        last.put("whole", Boolean.valueOf(changes.whole()));
        last.put("token", changeToken(changes.token().value()));
        pager.last(last);
    }

    private void comments(
            final Supplier<IssueTracker> tracker,
            final Map<String, Object> parameters,
            final Replies replies)
            throws IOException {
        final IssueRef issue =
                shaped("issue", () -> Issues2Wire.issueRef(required(parameters, "issue")));
        final List<Comment> comments = tracker.get().read(new View.Comments(issue));
        final Pager pager = new Pager(replies, List.of("comments"), null, Map.of());
        for (final Comment each : comments) {
            pager.add("comments", Issues2Wire.comment(each));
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
                                        Issues2Wire.string(
                                                required(parameters, "scope"), "scope")));
        final List<Label> labels = tracker.get().read(new View.Labels(scope));
        final List<Object> answer = new ArrayList<>();
        for (final Label each : labels) {
            answer.add(Issues2Wire.label(each));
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
                shaped(
                        "batches",
                        () -> Issues2Wire.each(parameters, "batches", Issues2Wire::batch));
        final List<BatchResult> results = tracker.get().execute(batches);
        if (results.size() != batches.size()) {
            throw error(
                    new Failure.Internal(
                            "The tracker answered another number of results than batches"));
        }
        final List<Object> answer = new ArrayList<>();
        for (int at = 0; at < results.size(); at++) {
            if (!results.get(at).batch().equals(batches.get(at).id())) {
                throw error(
                        new Failure.Internal(
                                "The tracker answered the results in another order than the batches"));
            }
            answer.add(Issues2Wire.batchResult(results.get(at)));
        }
        replies.last(Map.of("results", answer));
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
        final @Nullable String token = Issues2Wire.optionalText(parameters, name);
        return token == null ? null : Issues2Wire.token(token);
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
    private static String said(final RuntimeException failure, final String token) {
        final String message = failure.getMessage();
        final String said =
                message == null || message.isBlank() ? failure.getClass().getName() : message;
        return IssuesProtocol.scrubbed(said, token);
    }

    /** The interface's error of a failure. */
    private static VarlinkException error(final Failure failure) {
        return new VarlinkException(
                IFACE + "." + Issues2Wire.errorName(failure), Issues2Wire.errorParameters(failure));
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

        void add(final String list, final Object entry) {
            if (replies.streaming()) {
                final int size = Json.write(entry).getBytes(StandardCharsets.UTF_8).length + 1;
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
