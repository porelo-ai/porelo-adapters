package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.fuin.porelo.build.api.BuildReaderException;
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
import org.fuin.porelo.issues.api.view.Related;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.Caller;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The issues service on a real socket with a stand-in tracker, read through the client side. */
class IssuesServerTest {

    private static final String TOKEN = "s3cr3t-marker";

    private static final Access ACCESS = new Access(URI.create("https://tracker.example/"), TOKEN);

    private static final BoardRef BOARD = new BoardRef("acme/board");

    private static final String IFACE = IssuesContract.ISSUES.varlinkInterface();

    private static final Duration PATIENCE = Duration.ofSeconds(20);

    @TempDir Path directory;

    /** A tracker that answers what a test sets and remembers what it was asked. */
    private static final class FakeTracker implements IssueTracker {

        final List<View<?>> views = new CopyOnWriteArrayList<>();

        final List<List<Batch>> executed = new CopyOnWriteArrayList<>();

        final List<Duration> given = new CopyOnWriteArrayList<>();

        Function<View<?>, Object> reads =
                view -> {
                    throw new AssertionError("A read nobody expected: " + view);
                };

        Function<List<Batch>, List<BatchResult>> writes =
                batches -> {
                    throw new AssertionError("A write nobody expected: " + batches);
                };

        @Override
        @SuppressWarnings("unchecked")
        public <R> R read(final View<R> view, final Progress progress) {
            views.add(view);
            return (R) reads.apply(view);
        }

        @Override
        public List<BatchResult> execute(final List<Batch> batches, final Duration within) {
            executed.add(batches);
            given.add(within);
            return writes.apply(batches);
        }
    }

    /** A server on a socket, the tracker it opens for each call and the clients opened to it. */
    private final class Rig implements AutoCloseable {

        final FakeTracker tracker = new FakeTracker();

        final List<Map.Entry<Access, BoardRef>> opened = new CopyOnWriteArrayList<>();

        final VarlinkServer server;

        private final List<VarlinkClient> clients = new ArrayList<>();

        Rig(final String... functions) {
            server = new VarlinkServer(directory.resolve("i.sock"), AdapterProtocol.INTERFACE);
            final AdapterDescription description =
                    AdapterDescription.of(
                                    "tracker",
                                    List.of(),
                                    AdapterDescription.Service.of(
                                            IssuesContract.ISSUES, List.of("token"), functions))
                            .checked(List.of(IssuesContract.ISSUES));
            new IssuesService(
                            (access, board) -> {
                                opened.add(Map.entry(access, board));
                                return tracker;
                            })
                    .register(server, description);
            Thread.ofPlatform().daemon().start(server);
        }

        Rig() {
            this("read", "unlisted", "comments", "labels", "execute");
        }

        InstalledIssueTracker tracker() {
            return new InstalledIssueTracker(client(), ACCESS, BOARD, PATIENCE);
        }

        VarlinkClient client() {
            final VarlinkClient client = new VarlinkClient(server.socketPath());
            clients.add(client);
            return client;
        }

        @Override
        public void close() throws IOException {
            for (final VarlinkClient each : clients) {
                each.close();
            }
            server.close();
        }
    }

    private static Map<String, Object> parameters() {
        return new java.util.LinkedHashMap<>(
                Map.of(
                        "access",
                        Map.of("api", ACCESS.api().toString(), "token", TOKEN),
                        "board",
                        BOARD.value()));
    }

    private static List<Issue> bigIssues(final int count) {
        final List<Issue> issues = new ArrayList<>();
        for (int number = 1; number <= count; number++) {
            issues.add(IssuesExamples.sized(number, 200_000));
        }
        return issues;
    }

    private static int bytes(final Object reply) {
        return Json.write(reply).getBytes(StandardCharsets.UTF_8).length;
    }

    @Test
    void everyMethodOfTheDescriptionIsRegisteredAndEveryRegisteredMethodIsDescribed()
            throws IOException {
        // Harm: a method is described and never served, or served and never described.
        final Set<String> declared =
                Pattern.compile("(?m)^method (\\w+)\\(")
                        .matcher(IssuesContract.idl())
                        .results()
                        .map(match -> IFACE + "." + match.group(1))
                        .collect(Collectors.toSet());
        assertThat(
                        IssuesContract.ISSUES.functions().stream()
                                .flatMap(function -> function.methods().stream())
                                .map(IssuesContract.ISSUES::method)
                                .collect(Collectors.toSet()))
                .as("every method a function covers is published, and every published one covered")
                .isEqualTo(declared);
        assertThat(IssuesContract.idl())
                .as("the description names the interface the contract names")
                .contains("interface " + IFACE);
        try (Rig rig = new Rig()) {
            assertThat(
                            rig.server.methodNames().stream()
                                    .filter(name -> name.startsWith(IFACE + ".")))
                    .as("registered issues methods match the published description")
                    .containsExactlyInAnyOrderElementsOf(declared);
            // Harm: one method answers a task, which then works the board with its owner's token.
            for (final String method : declared) {
                assertThat(rig.server.allowedOf(method))
                        .as("who may call %s", method)
                        .contains(Allowed.OWNER);
            }
        }
        assertThat(IssuesContract.ISSUES.mandatory())
                .as("read is the one mandatory function")
                .containsExactly("read");
    }

    @Test
    void aWholeBoardTooLongForOneReplyArrivesWholeInOrderWithTheTokenOfTheLastReplyOnly()
            throws IOException {
        // Harm: a long board is cut short, reordered or sent as one reply no reader accepts.
        final List<Issue> issues = bigIssues(30);
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> new BoardContent(issues, new ChangeToken("board-7"));
            final List<Map<String, Object>> replies = new ArrayList<>();
            rig.client()
                    .callMore(
                            IFACE + ".WholeBoard",
                            parameters(),
                            reply -> {
                                replies.add(reply);
                                return true;
                            });
            assertThat(replies.size())
                    .as("a board of about 6 MB needs several replies")
                    .isGreaterThan(2);
            long sent = 0;
            for (int at = 0; at < replies.size(); at++) {
                final Map<String, Object> reply = replies.get(at);
                final boolean last = at == replies.size() - 1;
                sent += ((List<?>) reply.get("issues")).size();
                assertThat(bytes(reply))
                        .as("reply %d holds under 1 MiB of JSON", at)
                        .isLessThan(1024 * 1024);
                assertThat(reply.get("continues"))
                        .as("reply %d continues unless it is the last", at)
                        .isEqualTo(!last);
                assertThat(reply.get("read"))
                        .as("reply %d counts the issues sent so far", at)
                        .isEqualTo(sent);
                assertThat(reply.get("token") != null)
                        .as("reply %d carries the token only when it is the last", at)
                        .isEqualTo(last);
            }
            assertThat(sent).as("every issue was sent").isEqualTo(issues.size());

            final List<Integer> progress = new ArrayList<>();
            final BoardContent whole = rig.tracker().read(new View.WholeBoard(), progress::add);
            assertThat(whole.issues())
                    .as("the board arrives whole and in the board's order")
                    .isEqualTo(issues);
            assertThat(whole.token())
                    .as("the token of the last reply is the board's")
                    .isEqualTo(new ChangeToken("board-7"));
            assertThat(progress)
                    .as("progress is told after each reply, never falling, ending at the count")
                    .isSorted()
                    .hasSizeGreaterThan(2)
                    .endsWith(30);
        }
    }

    @Test
    void anEmptyBoardIsOneReplyWithItsToken() throws IOException {
        // Harm: a board without issues is answered with nothing and its token is lost.
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> new BoardContent(List.of(), new ChangeToken("empty"));
            assertThat(rig.tracker().read(new View.WholeBoard()))
                    .as("an empty board with its token")
                    .isEqualTo(new BoardContent(List.of(), new ChangeToken("empty")));
        }
    }

    @Test
    void aReloadReachesTheTrackerAsAReloadAndAWholeBoardAsAWholeBoard() throws IOException {
        // Harm: a person's reload reaches the tracker as a whole read the cache answers, or every
        // whole read as a reload that throws the cache away.
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> new BoardContent(List.of(), new ChangeToken("t"));
            rig.tracker().read(new View.Reload());
            rig.tracker().read(new View.WholeBoard());
            assertThat(rig.tracker.views)
                    .as("each view as it was asked")
                    .containsExactly(new View.Reload(), new View.WholeBoard());
        }
    }

    @Test
    void aCallThatDidNotAskForMoreIsAnsweredInOneReplyWithTheTokenOnIt() throws IOException {
        // Harm: a caller without more reads the first of several replies and loses the connection.
        final List<Issue> issues = bigIssues(3);
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> new BoardContent(issues, new ChangeToken("board-1"));
            final Map<String, Object> reply =
                    rig.client().call(IFACE + ".WholeBoard", parameters());
            assertThat(((List<?>) reply.get("issues")).size())
                    .as("all issues are in the one reply")
                    .isEqualTo(3);
            assertThat(reply)
                    .as("the one reply is the last")
                    .containsEntry("continues", false)
                    .containsEntry("token", "board-1")
                    .containsEntry("read", 3L);
        }
    }

    @Test
    void unlistedAnswersTheWholePictureWithItsFailedScopes() throws IOException {
        // Harm: a scope that failed is read as one without issues, and what the caller held of it
        // is
        // dropped.
        final UnlistedContent content =
                new UnlistedContent(
                        List.of(IssuesExamples.FULL, IssuesExamples.BARE),
                        Map.of(
                                new ScopeRef("acme/lib"),
                                new Failure.RateLimited(Duration.ofSeconds(30), "Slow down"),
                                new ScopeRef("acme/old"),
                                new Failure.NotFound("acme/old", "Gone")));
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> content;
            assertThat(rig.tracker().read(new View.Unlisted()))
                    .as("the whole picture and the failed scopes")
                    .isEqualTo(content);
            assertThat(rig.tracker.views)
                    .as("the tracker was asked for the whole picture")
                    .containsExactly(new View.Unlisted());
        }
    }

    @Test
    void unlistedInSeveralRepliesKeepsEveryIssueAndItsFailedScopes() throws IOException {
        // Harm: what comes after the issues, the failed scopes, is lost with the last reply.
        final UnlistedContent content =
                new UnlistedContent(
                        bigIssues(12),
                        Map.of(new ScopeRef("acme/lib"), new Failure.Unreachable("Down")));
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> content;
            assertThat(rig.tracker().read(new View.Unlisted()))
                    .as("a long answer arrives whole")
                    .isEqualTo(content);
        }
    }

    @Test
    void changedSinceAnswersTheChangedTheGoneWhetherItIsWholeAndTheFailedScopes()
            throws IOException {
        // Harm: a caller told of changes it was not, or of the whole board as a delta, drops or
        // keeps wrongly.
        final Changes changes =
                new Changes(
                        new ChangeToken("c-4"),
                        bigIssues(11),
                        List.of(new IssueRef("acme/app#7")),
                        true,
                        Map.of(
                                new ScopeRef("acme/lib"),
                                new Failure.NotFound("acme/lib", "Gone"),
                                new ScopeRef("acme/old"),
                                new Failure.Refused(null, "Forbidden")));
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> changes;
            assertThat(rig.tracker().read(new View.ChangedSince(new ChangeToken("c-3"))))
                    .as("the changes since a token")
                    .isEqualTo(changes);
            assertThat(rig.tracker.views)
                    .as("the tracker was given the token")
                    .containsExactly(new View.ChangedSince(new ChangeToken("c-3")));
        }
    }

    @Test
    void issuesAreAnsweredByTheReferenceAskedEvenForAScopeRenamedSince() throws IOException {
        // Harm: an issue asked by its old reference comes back under the new one and its caller
        // finds nothing.
        final Issue renamed = IssuesExamples.issue("new/app#1", "Renamed", "b", false);
        final IssueRef old = new IssueRef("old/app#1");
        final IssueRef plain = new IssueRef("acme/app#12");
        final IssueRef parent = new IssueRef("acme/app#1");
        final IssueSet set =
                new IssueSet(
                        Map.of(
                                old,
                                renamed,
                                plain,
                                IssuesExamples.FULL,
                                parent,
                                IssuesExamples.BARE),
                        List.of(new IssueRef("acme/app#99")));
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> set;
            final List<IssueRef> refs = List.of(old, plain, new IssueRef("acme/app#99"));
            final IssueSet answered =
                    rig.tracker()
                            .read(new View.Issues(refs, Set.of(Related.PARENT, Related.BLOCKERS)));
            assertThat(answered)
                    .as("the issues keyed by the references asked, and the missing one")
                    .isEqualTo(set);
            assertThat(answered.issue(old).orElseThrow().ref())
                    .as("the renamed issue is the one asked by the old reference")
                    .isEqualTo(new IssueRef("new/app#1"));
            assertThat(rig.tracker.views)
                    .as("the tracker was asked for the references and what comes with them")
                    .containsExactly(
                            new View.Issues(refs, Set.of(Related.PARENT, Related.BLOCKERS)));

            final List<Map<String, Object>> replies = new ArrayList<>();
            final Map<String, Object> raw = parameters();
            raw.put("refs", List.of(old.value(), plain.value(), "acme/app#99"));
            raw.put("related", List.of());
            rig.client()
                    .callMore(
                            IFACE + ".Issues",
                            raw,
                            reply -> {
                                replies.add(reply);
                                return true;
                            });
            final List<?> asked = (List<?>) replies.getFirst().get("issues");
            assertThat(asked.stream().<Object>map(each -> ((Map<?, ?>) each).get("asked")).toList())
                    .as("the asked ones come in the order asked, the others after them")
                    .containsExactly("old/app#1", "acme/app#12", "acme/app#1");
        }
    }

    @Test
    void manyIssuesAskedAreAnsweredInSeveralRepliesAndKeepTheirKeys() throws IOException {
        // Harm: a long answer of issues by reference is cut at the first reply.
        final Map<IssueRef, Issue> issues = new java.util.LinkedHashMap<>();
        for (final Issue each : bigIssues(12)) {
            issues.put(each.ref(), each);
        }
        final IssueSet set = new IssueSet(issues, List.of(new IssueRef("acme/app#99")));
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> set;
            final List<Integer> progress = new ArrayList<>();
            assertThat(
                            rig.tracker()
                                    .read(
                                            new View.Issues(List.copyOf(issues.keySet()), Set.of()),
                                            progress::add))
                    .as("a long answer arrives whole")
                    .isEqualTo(set);
            assertThat(progress).as("it took several replies").hasSizeGreaterThan(1).endsWith(12);
        }
    }

    @Test
    void theSchemaTheCommentsAndTheLabelsArriveEqual() throws IOException {
        // Harm: the board's schema, an issue's comments or a scope's labels change on the way.
        final List<Comment> comments = new ArrayList<>();
        for (int number = 0; number < 6; number++) {
            comments.add(
                    new Comment(
                            new org.fuin.porelo.issues.api.model.CommentRef("c-" + number),
                            null,
                            IssuesExamples.AUTHOR,
                            java.time.Instant.parse("2026-01-01T00:00:00Z"),
                            "y".repeat(300_000)));
        }
        final List<Label> labels =
                List.of(new Label("bug", "d73a4a", "Broken"), new Label("plain", null, null));
        try (Rig rig = new Rig()) {
            rig.tracker.reads =
                    view ->
                            switch (view) {
                                case View.BoardSchema schema -> IssuesExamples.SCHEMA;
                                case View.Comments asked -> comments;
                                case View.Labels asked -> labels;
                                default -> throw new AssertionError(view);
                            };
            final InstalledIssueTracker tracker = rig.tracker();
            assertThat(tracker.read(new View.BoardSchema()))
                    .as("the schema")
                    .isEqualTo(IssuesExamples.SCHEMA);
            assertThat(tracker.read(new View.Comments(new IssueRef("acme/app#12"))))
                    .as("the comments, which took several replies")
                    .isEqualTo(comments);
            assertThat(tracker.read(new View.Labels(new ScopeRef("acme/app"))))
                    .as("the labels")
                    .isEqualTo(labels);
            assertThat(rig.tracker.views)
                    .as("the tracker was asked what the caller asked")
                    .containsExactly(
                            new View.BoardSchema(),
                            new View.Comments(new IssueRef("acme/app#12")),
                            new View.Labels(new ScopeRef("acme/app")));
        }
    }

    @Test
    void eachFailureCaseOfAReadArrivesAsTheSameFailure() throws IOException {
        // Harm: a rate limit arrives as an unknown error and the caller does not wait.
        for (final Failure failure : IssuesExamples.failures()) {
            try (Rig rig = new Rig()) {
                rig.tracker.reads =
                        view -> {
                            throw new TrackerException(failure);
                        };
                assertThatThrownBy(() -> rig.tracker().read(new View.WholeBoard()))
                        .as("the failure %s", failure)
                        .isInstanceOfSatisfying(
                                TrackerException.class,
                                thrown ->
                                        assertThat(thrown.failure())
                                                .as("the failure that arrived")
                                                .isEqualTo(failure));
            }
            Thread.yield();
            directory.resolve("i.sock").toFile().delete();
        }
    }

    @Test
    void everyViewArrivesAFailureOfItsReadAsTheSameFailure() throws IOException {
        // Harm: one method answers a failure in a way the others do not.
        final Failure failure =
                new Failure.NotSupported(
                        org.fuin.porelo.issues.api.model.Capability.UNLISTED, "None");
        try (Rig rig = new Rig()) {
            rig.tracker.reads =
                    view -> {
                        throw new TrackerException(failure);
                    };
            final InstalledIssueTracker tracker = rig.tracker();
            for (final View<?> view :
                    List.<View<?>>of(
                            new View.BoardSchema(),
                            new View.WholeBoard(),
                            new View.Unlisted(),
                            new View.Issues(new IssueRef("a#1")),
                            new View.ChangedSince(new ChangeToken("t")),
                            new View.Comments(new IssueRef("a#1")),
                            new View.Labels(new ScopeRef("a/b")))) {
                assertThatThrownBy(() -> tracker.read(view))
                        .as("the view %s", view)
                        .isInstanceOfSatisfying(
                                TrackerException.class,
                                thrown ->
                                        assertThat(thrown.failure())
                                                .as("the failure of %s", view)
                                                .isEqualTo(failure));
            }
        }
    }

    @Test
    void aBatchOfEachKindOfResultArrivesEqualAndTheTrackerGotTheBatchesAsSent() throws IOException {
        // Harm: a written batch, a conflict or a refusal changes on the way, or a command is
        // altered when sent.
        final List<Batch> batches = new ArrayList<>();
        for (final String id : List.of("b1", "b2", "b3", "b4", "b5")) {
            batches.add(IssuesExamples.batch(id));
        }
        final List<BatchResult> results = IssuesExamples.batchResults();
        try (Rig rig = new Rig()) {
            rig.tracker.writes = sent -> results;
            final List<BatchResult> answered =
                    rig.tracker().execute(batches, Duration.ofMinutes(5));
            assertThat(answered)
                    .as("a written, an empty written, a conflict and two not written batches")
                    .isEqualTo(results);
            assertThat(rig.tracker.executed)
                    .as("the tracker was given the batches as the caller built them")
                    .containsExactly(batches);
            assertThat(rig.tracker.given)
                    .as("the tracker was given the time the caller gave")
                    .containsExactly(Duration.ofMinutes(5));
        }
    }

    @Test
    void anExecuteWithoutAnAnswerLeavesEveryCommandUnknownAndASingleBatchIsOneCall()
            throws IOException {
        // Harm: a batch whose write may have happened is reported as not written, and sent again.
        final Batch batch = IssuesExamples.batch("b1");
        try (Rig rig = new Rig()) {
            rig.tracker.writes =
                    sent -> {
                        throw new IllegalStateException("The tracker broke with " + TOKEN);
                    };
            final BatchResult result = rig.tracker().execute(batch, Duration.ofMinutes(5));
            assertThat(result)
                    .as("every command is unknown, nothing is claimed of what was written")
                    .isInstanceOfSatisfying(
                            BatchResult.Written.class,
                            written -> {
                                assertThat(written.commands())
                                        .as("a result for each command")
                                        .hasSameSizeAs(batch.commands())
                                        .allMatch(each -> each instanceof CommandResult.Unknown);
                                assertThat(written.whole())
                                        .as("such a batch is not whole")
                                        .isFalse();
                            });
        }
    }

    @Test
    void theLentTokenNeverShowsInAnyExceptionMessage() throws IOException {
        // Harm: a tracker's message echoing the token reaches a log through an exception.
        final List<Throwable> thrown = new ArrayList<>();
        final List<Function<View<?>, Object>> trackers =
                List.of(
                        view -> {
                            throw new IllegalStateException("broke with " + TOKEN + " inside");
                        },
                        view -> {
                            throw new TrackerException(
                                    new Failure.Unreachable("down at " + TOKEN + "@host"));
                        },
                        view -> {
                            throw new TrackerException(new Failure.NotFound(TOKEN, "no " + TOKEN));
                        },
                        view -> {
                            throw new TrackerException(
                                    new Failure.Refused(null, "refused for " + TOKEN),
                                    new IllegalStateException(TOKEN));
                        });
        for (final Function<View<?>, Object> reads : trackers) {
            try (Rig rig = new Rig()) {
                rig.tracker.reads = reads;
                try {
                    rig.tracker().read(new View.WholeBoard());
                    thrown.add(new AssertionError("a read that did not fail"));
                } catch (RuntimeException ex) {
                    thrown.add(ex);
                }
                assertThat(rig.opened)
                        .as(
                                "the token was lent to the tracker, so its absence below means something")
                        .singleElement()
                        .satisfies(each -> assertThat(each.getKey().token()).isEqualTo(TOKEN));
            }
            directory.resolve("i.sock").toFile().delete();
        }
        assertThat(thrown).as("each read failed").hasSize(4);
        for (final Throwable each : thrown) {
            for (Throwable link = each; link != null; link = link.getCause()) {
                assertThat(String.valueOf(link.getMessage()))
                        .as("the message of %s", link.getClass().getSimpleName())
                        .doesNotContain(TOKEN);
                assertThat(link.toString()).as("the text of %s", link).doesNotContain(TOKEN);
            }
        }
        assertThat(ACCESS.toString()).as("an access shown").doesNotContain(TOKEN);
    }

    @Test
    void anAdapterThatEchoesTheTokenInAnErrorOrABadReplyIsScrubbedOnTheClientToo()
            throws IOException {
        // Harm: a misbehaving adapter puts the token into the exception its caller logs.
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("m.sock"), AdapterProtocol.INTERFACE)) {
            server.serving(IFACE, IssuesContract.idl());
            server.method(
                    IFACE,
                    "WholeBoard",
                    Allowed.OWNER,
                    (caller, parameters, replies) -> {
                        throw new VarlinkException(IFACE + ".Bogus", Map.of("message", TOKEN));
                    });
            server.method(
                    IFACE,
                    "Schema",
                    Allowed.OWNER,
                    (caller, parameters, replies) -> {
                        throw new VarlinkException(
                                IFACE + ".NotFound",
                                Map.of("what", TOKEN, "message", "no " + TOKEN));
                    });
            server.method(
                    IFACE,
                    "Labels",
                    Allowed.OWNER,
                    (caller, parameters, replies) -> {
                        throw new VarlinkException(
                                IFACE + ".RateLimited", Map.of("message", TOKEN));
                    });
            Thread.ofPlatform().daemon().start(server);
            final List<Throwable> thrown = new ArrayList<>();
            for (final View<?> view :
                    List.<View<?>>of(
                            new View.WholeBoard(),
                            new View.BoardSchema(),
                            new View.Labels(new ScopeRef("a/b")))) {
                try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                    new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE).read(view);
                    thrown.add(new AssertionError("a read that did not fail"));
                } catch (RuntimeException ex) {
                    thrown.add(ex);
                }
            }
            assertThat(thrown.get(0))
                    .as("an error the interface does not declare")
                    .isInstanceOf(BuildReaderException.class);
            assertThat(thrown.get(1))
                    .as("a declared error with the token in it")
                    .isInstanceOfSatisfying(
                            TrackerException.class,
                            ex ->
                                    assertThat(ex.failure())
                                            .as("the failure without the token")
                                            .isEqualTo(
                                                    new Failure.NotFound("[token]", "no [token]")));
            assertThat(thrown.get(2))
                    .as("a declared error out of its shape")
                    .isInstanceOf(BuildReaderException.class);
            for (final Throwable each : thrown) {
                assertThat(String.valueOf(each.getMessage()))
                        .as("the message of %s", each)
                        .doesNotContain(TOKEN);
            }
        }
    }

    @Test
    void aReplyThatBreaksTheStreamRulesIsRefusedAsTheAdaptersFaultNotAsANullPointer()
            throws IOException {
        // Harm: a stream that lies about its count, token or end is believed and the board is
        // wrong.
        final Map<String, Object> ok = new java.util.LinkedHashMap<>();
        ok.put("issues", List.of());
        ok.put("read", 0L);
        ok.put("continues", false);
        ok.put("token", "t");
        final List<Map<String, List<Map<String, Object>>>> cases = new ArrayList<>();
        cases.add(Map.of("no continues", List.of(without(ok, "continues"))));
        cases.add(Map.of("no token on the last", List.of(without(ok, "token"))));
        cases.add(Map.of("a wrong count", List.of(with(ok, "read", 5L))));
        cases.add(Map.of("no count", List.of(without(ok, "read"))));
        cases.add(Map.of("issues no list", List.of(with(ok, "issues", "x"))));
        cases.add(
                Map.of(
                        "a token before the end",
                        List.of(with(with(ok, "continues", true), "token", "t"))));
        cases.add(
                Map.of(
                        "the last still continues",
                        List.of(with(without(ok, "token"), "continues", true))));
        cases.add(Map.of("a reply after the last", List.of(ok, ok)));
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("s.sock"), AdapterProtocol.INTERFACE)) {
            server.serving(IFACE, IssuesContract.idl());
            final java.util.concurrent.atomic.AtomicReference<List<Map<String, Object>>> script =
                    new java.util.concurrent.atomic.AtomicReference<>(List.of());
            server.method(
                    IFACE,
                    "WholeBoard",
                    Allowed.OWNER,
                    (caller, parameters, replies) -> {
                        final List<Map<String, Object>> frames = script.get();
                        for (int at = 0; at < frames.size() - 1; at++) {
                            replies.more(frames.get(at));
                        }
                        replies.last(frames.getLast());
                    });
            Thread.ofPlatform().daemon().start(server);
            for (final Map<String, List<Map<String, Object>>> each : cases) {
                final String name = each.keySet().iterator().next();
                script.set(each.get(name));
                try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                    assertThatThrownBy(
                                    () ->
                                            new InstalledIssueTracker(
                                                            client, ACCESS, BOARD, PATIENCE)
                                                    .read(new View.WholeBoard()))
                            .as("a stream with %s", name)
                            .isInstanceOf(BuildReaderException.class);
                }
            }
        }
    }

    @Test
    void aTaskCallingTheIssuesInterfaceIsAnsweredNothingAndOpensNoTracker() throws IOException {
        // Harm: a task reads or writes the board with the forge token Porelo passed for its owner.
        final FakeTracker tracker = new FakeTracker();
        final List<BoardRef> opened = new CopyOnWriteArrayList<>();
        try (VarlinkServer server =
                new VarlinkServer(
                        directory.resolve("t.sock"),
                        AdapterProtocol.INTERFACE,
                        (channel, call) -> new Caller.Task("project", "task"))) {
            new IssuesService(
                            (access, board) -> {
                                opened.add(board);
                                return tracker;
                            })
                    .register(
                            server,
                            AdapterDescription.of(
                                            "tracker",
                                            List.of(),
                                            AdapterDescription.Service.of(
                                                    IssuesContract.ISSUES,
                                                    List.of("token"),
                                                    "read",
                                                    "execute"))
                                    .checked(List.of(IssuesContract.ISSUES)));
            Thread.ofPlatform().daemon().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final InstalledIssueTracker installed =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE);
                assertThatThrownBy(() -> installed.read(new View.WholeBoard()))
                        .as("a read by a task")
                        .isInstanceOf(BuildReaderException.class);
            }
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final InstalledIssueTracker installed =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE);
                assertThat(
                                installed.execute(
                                        List.of(IssuesExamples.batch("b1")), Duration.ofMinutes(5)))
                        .as("a write by a task is claimed written nowhere")
                        .singleElement()
                        .isInstanceOfSatisfying(
                                BatchResult.Written.class,
                                written ->
                                        assertThat(written.commands())
                                                .allMatch(
                                                        each ->
                                                                each
                                                                        instanceof
                                                                        CommandResult.Unknown));
            }
        }
        assertThat(opened).as("trackers opened for a task").isEmpty();
        assertThat(tracker.views).as("reads a task reached").isEmpty();
        assertThat(tracker.executed).as("writes a task reached").isEmpty();
    }

    private static Map<String, Object> without(final Map<String, Object> map, final String key) {
        final Map<String, Object> copy = new java.util.LinkedHashMap<>(map);
        copy.remove(key);
        return copy;
    }

    private static Map<String, Object> with(
            final Map<String, Object> map, final String key, final Object value) {
        final Map<String, Object> copy = new java.util.LinkedHashMap<>(map);
        copy.put(key, value);
        return copy;
    }

    @Test
    void aFunctionTheDescribeLeavesOutIsAnsweredNotSupportedAndTheTrackerIsNeverOpened()
            throws IOException {
        // Harm: a function the adapter did not declare is served, past what Porelo checked of it.
        try (Rig rig = new Rig("read")) {
            final InstalledIssueTracker tracker = rig.tracker();
            assertThatThrownBy(() -> tracker.read(new View.Unlisted()))
                    .as("unlisted is left out")
                    .isInstanceOfSatisfying(
                            FunctionNotSupported.class,
                            ex ->
                                    assertThat(ex.function())
                                            .as("the function")
                                            .isEqualTo("unlisted"));
            assertThatThrownBy(() -> tracker.read(new View.Comments(new IssueRef("a#1"))))
                    .as("comments are left out")
                    .isInstanceOf(FunctionNotSupported.class);
            assertThatThrownBy(() -> tracker.read(new View.Labels(new ScopeRef("a/b"))))
                    .as("labels are left out")
                    .isInstanceOf(FunctionNotSupported.class);
            assertThatThrownBy(
                            () ->
                                    tracker.execute(
                                            IssuesExamples.batch("b1"), Duration.ofMinutes(5)))
                    .as("execute is left out")
                    .isInstanceOf(FunctionNotSupported.class);
            assertThat(rig.opened).as("no tracker was opened for any of them").isEmpty();
            assertThat(rig.tracker.views).as("nothing was read").isEmpty();
        }
    }

    @Test
    void aCallWithAMisshapenParameterIsAnsweredInvalidParameterNamingItAndNoTrackerIsOpened()
            throws IOException {
        // Harm: a call without its access reaches a tracker as null.
        try (Rig rig = new Rig()) {
            final VarlinkClient client = rig.client();
            final Map<String, Object> noAccess = parameters();
            noAccess.remove("access");
            assertThatThrownBy(() -> client.call(IFACE + ".Schema", noAccess))
                    .as("a call without its access")
                    .isInstanceOfSatisfying(
                            VarlinkException.class,
                            ex -> {
                                assertThat(ex.getErrorName())
                                        .as("the error")
                                        .isEqualTo("org.varlink.service.InvalidParameter");
                                assertThat(ex.getParameters())
                                        .as("it names the parameter")
                                        .isEqualTo(Map.of("parameter", "access"));
                            });
            final Map<String, Object> noToken = parameters();
            noToken.put("access", Map.of("api", "https://tracker.example/"));
            assertThatThrownBy(() -> client.call(IFACE + ".Schema", noToken))
                    .as("an access without its token")
                    .isInstanceOf(VarlinkException.class)
                    .hasMessageContaining("access");
            final Map<String, Object> badBatch = parameters();
            badBatch.put(
                    "batches",
                    List.of(Map.of("id", "b1", "expectations", List.of(), "commands", List.of())));
            assertThatThrownBy(() -> client.call(IFACE + ".Execute", badBatch))
                    .as("a batch without a command")
                    .isInstanceOfSatisfying(
                            VarlinkException.class,
                            ex ->
                                    assertThat(ex.getParameters())
                                            .as("it names the parameter")
                                            .isEqualTo(Map.of("parameter", "batches")));
            final Map<String, Object> noTime = parameters();
            noTime.put("batches", List.of(IssuesWire.batch(IssuesExamples.batch("b1"))));
            noTime.put("withinMillis", 0);
            assertThatThrownBy(() -> client.call(IFACE + ".Execute", noTime))
                    .as("a write given no time")
                    .isInstanceOfSatisfying(
                            VarlinkException.class,
                            ex ->
                                    assertThat(ex.getParameters())
                                            .as("it names the parameter")
                                            .isEqualTo(Map.of("parameter", "withinMillis")));
            final Map<String, Object> badSince = parameters();
            badSince.put("since", "line\nbreak");
            assertThatThrownBy(() -> client.call(IFACE + ".ChangedSince", badSince))
                    .as("a since token that is no plain text")
                    .isInstanceOfSatisfying(
                            VarlinkException.class,
                            ex ->
                                    assertThat(ex.getParameters())
                                            .as("it names the parameter")
                                            .isEqualTo(Map.of("parameter", "since")));
            assertThat(rig.opened).as("no tracker was opened for any of them").isEmpty();
        }
    }

    @Test
    void theBoardAndTheAccessOfEveryCallReachTheTrackerOpenedForIt() throws IOException {
        // Harm: a call is carried out on another board or with another token than the caller's.
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> IssuesExamples.SCHEMA;
            rig.tracker().read(new View.BoardSchema());
            final Access nowhere = new Access(null, "other");
            try (VarlinkClient client = new VarlinkClient(rig.server.socketPath())) {
                new InstalledIssueTracker(client, nowhere, new BoardRef("acme/other"), PATIENCE)
                        .read(new View.BoardSchema());
            }
            assertThat(rig.opened)
                    .as("each call opened the tracker with its own board and access")
                    .containsExactly(
                            Map.entry(ACCESS, BOARD),
                            Map.entry(nowhere, new BoardRef("acme/other")));
        }
    }
}
