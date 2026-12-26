package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.BuildServer;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.contracts.adapter.issues.Operation;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.HttpClient.PlainEvent;
import org.fuin.porelo.contracts.http.HttpServer;
import org.fuin.porelo.contracts.http.Limits;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.contracts.http.standin.Script;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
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
import org.fuin.porelo.issues.api.view.Related;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The issues service on a real socket with a stand-in tracker, read through the client side. */
class IssuesServerTest {

    private static final String TOKEN = "s3cr3t-marker";

    private static final Access ACCESS = new Access(URI.create("https://tracker.example/"), TOKEN);

    private static final BoardRef BOARD = new BoardRef("acme/board");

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

        final List<List<Object>> transfers = new CopyOnWriteArrayList<>();

        @Nullable Supplier<Object> transfer;

        @Override
        public URI attach(
                final IssueRef issue, final Path file, final String name, final String type) {
            transfers.add(List.of(issue, file, name, type));
            return transfer == null
                    ? IssueTracker.super.attach(issue, file, name, type)
                    : (URI) transfer.get();
        }

        @Override
        public FetchedAttachment fetch(final IssueRef issue, final URI address, final Path into) {
            transfers.add(List.of(issue, address, into));
            return transfer == null
                    ? IssueTracker.super.fetch(issue, address, into)
                    : (FetchedAttachment) transfer.get();
        }
    }

    /** The service served as an adapter serves it, its tracker and the clients opened to it. */
    private final class Rig implements AutoCloseable {

        final FakeTracker tracker = new FakeTracker();

        final List<Map.Entry<Access, BoardRef>> opened = new CopyOnWriteArrayList<>();

        final AtomicInteger connections = new AtomicInteger();

        private final Path socket = directory.resolve("s").resolve("i" + rigs++ + ".sock");

        private final BuildServer server;

        private final List<HttpClient> clients = new ArrayList<>();

        Rig(final String... functions) {
            server =
                    IssuesOverSocket.served(
                            socket,
                            new IssuesService(
                                    (access, board) -> {
                                        opened.add(Map.entry(access, board));
                                        return tracker;
                                    }),
                            functions);
        }

        Rig() {
            this("read", "unlisted", "comments", "labels", "execute", "attachments");
        }

        InstalledIssueTracker tracker() {
            return tracker(ACCESS, BOARD);
        }

        InstalledIssueTracker tracker(final Access access, final BoardRef board) {
            return new InstalledIssueTracker(client(), access, board, PATIENCE);
        }

        HttpClient client() {
            final HttpClient client = IssuesOverSocket.client(socket, connections);
            clients.add(client);
            return client;
        }

        @Override
        public void close() {
            clients.forEach(HttpClient::close);
            server.close();
        }
    }

    private int rigs;

    private static Map<String, Object> parameters() {
        return IssuesOverSocket.parameters(ACCESS, BOARD.value());
    }

    private static List<Issue> bigIssues(final int count) {
        final List<Issue> issues = new ArrayList<>();
        for (int number = 1; number <= count; number++) {
            issues.add(IssuesExamples.sized(number, 200_000));
        }
        return issues;
    }

    @Test
    void everyMethodOfTheDescriptionIsRegisteredAndEveryRegisteredMethodIsDescribed()
            throws IOException {
        // Harm: a call is described and never served, or served and never described.
        final Set<String> declared =
                Set.of(Operation.values()).stream()
                        .map(Operation::call)
                        .collect(Collectors.toSet());
        assertThat(
                        IssuesContract.CONTRACT.functions().stream()
                                .flatMap(function -> function.calls().stream())
                                .collect(Collectors.toSet()))
                .as("every call a function covers is published, and every published one covered")
                .isEqualTo(declared);
        assertThat(Operation.values())
                .as("every call is one of the contract the describe names")
                .allMatch(each -> each.contract().equals(IssuesContract.CONTRACT.contract()));
        final ContractRoutes routes =
                new IssuesService(
                                (access, board) -> {
                                    throw new AssertionError("A tracker nobody expected");
                                })
                        .routes(
                                IssuesOverSocket.description(
                                        "read",
                                        "unlisted",
                                        "comments",
                                        "labels",
                                        "execute",
                                        "attachments"));
        assertThat(routes.contract()).as("the contract served").isEqualTo(IssuesContract.CONTRACT);
        assertThat(routes.routes())
                .as("the calls served match the published ones")
                .extracting(route -> route.operation().call())
                .containsExactlyInAnyOrderElementsOf(declared);
        // Harm: one call answers a task, which then works the board with its owner's token.
        assertThat(routes.routes())
                .as("who may make each call")
                .allMatch(route -> route.allowed() == Allowed.OWNER);
        try (Rig rig = new Rig()) {
            final HttpClient client = rig.client();
            for (final Operation each : Operation.values()) {
                assertThat(IssuesOverSocket.asked(client, each, Map.of()).document())
                        .as("%s is there and reads its parameters", each)
                        .containsEntry("error", "InvalidParameter");
            }
        }
        assertThat(
                        IssuesContract.CONTRACT.functions().stream()
                                .filter(function -> function.mandatory())
                                .map(function -> function.name()))
                .as("read is the one mandatory function")
                .containsExactly("read");
    }

    @Test
    void aWholeBoardTooLongForOneAnswerArrivesWholeInOrderWithTheTokenOfTheLastAnswerOnly()
            throws IOException {
        // Harm: a long board is cut short, reordered or sent as one answer no reader accepts.
        final List<Issue> issues = bigIssues(30);
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> new BoardContent(issues, new ChangeToken("board-7"));
            final List<PlainEvent> events =
                    IssuesOverSocket.streamed(rig.client(), Operation.WHOLE_BOARD, parameters())
                            .events();
            assertThat(events.size())
                    .as("a board of about 6 MB needs several answers")
                    .isGreaterThan(2);
            long sent = 0;
            for (int at = 0; at < events.size(); at++) {
                final PlainEvent event = events.get(at);
                final Map<String, Object> answer = IssuesOverSocket.document(event.data());
                final boolean last = at == events.size() - 1;
                sent += ((List<?>) answer.get("issues")).size();
                assertThat(event.name())
                        .as("answer %d comes as last only when it is", at)
                        .isEqualTo(last ? "last" : "more");
                assertThat(event.data().getBytes(StandardCharsets.UTF_8).length)
                        .as("answer %d holds under 1 MiB of JSON", at)
                        .isLessThan(1024 * 1024);
                assertThat(answer.get("continues"))
                        .as("answer %d continues unless it is the last", at)
                        .isEqualTo(!last);
                assertThat(answer.get("read"))
                        .as("answer %d counts the issues sent so far", at)
                        .isEqualTo(sent);
                assertThat(answer.get("token") != null)
                        .as("answer %d carries the token only when it is the last", at)
                        .isEqualTo(last);
            }
            assertThat(sent).as("every issue was sent").isEqualTo(issues.size());

            final List<Integer> progress = new ArrayList<>();
            final BoardContent whole = rig.tracker().read(new View.WholeBoard(), progress::add);
            assertThat(whole.issues())
                    .as("the board arrives whole and in the board's order")
                    .isEqualTo(issues);
            assertThat(whole.token())
                    .as("the token of the last answer is the board's")
                    .isEqualTo(new ChangeToken("board-7"));
            assertThat(progress)
                    .as("progress is told after each answer, never falling, ending at the count")
                    .isSorted()
                    .hasSizeGreaterThan(2)
                    .endsWith(30);
        }
    }

    @Test
    void anEmptyBoardIsOneAnswerWithItsToken() throws IOException {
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
    void aCallThatDidNotAskForMoreIsAnsweredInOneAnswerWithTheTokenOnIt() throws IOException {
        // Harm: a caller that asked for no stream reads the first of several answers as the whole.
        final List<Issue> issues = bigIssues(3);
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> new BoardContent(issues, new ChangeToken("board-1"));
            final Map<String, Object> answer =
                    IssuesOverSocket.asked(rig.client(), Operation.WHOLE_BOARD, parameters())
                            .document();
            assertThat((List<?>) answer.get("issues"))
                    .as("all issues are in the one answer")
                    .hasSize(3);
            assertThat(answer)
                    .as("the one answer is the last")
                    .containsEntry("continues", false)
                    .containsEntry("token", "board-1")
                    .containsEntry("read", 3L);
        }
    }

    @Test
    void unlistedAnswersTheWholePictureWithItsFailedScopes() throws IOException {
        // Harm: a scope that failed is read as one without issues, and what the caller held of it
        // is dropped.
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
    void unlistedInSeveralAnswersKeepsEveryIssueAndItsFailedScopes() throws IOException {
        // Harm: what comes after the issues, the failed scopes, is lost with the last answer.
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

            final Map<String, Object> raw = parameters();
            raw.put("refs", List.of(old.value(), plain.value(), "acme/app#99"));
            raw.put("related", List.of());
            final List<PlainEvent> events =
                    IssuesOverSocket.streamed(rig.client(), Operation.ISSUES, raw).events();
            final List<?> asked =
                    (List<?>) IssuesOverSocket.document(events.getFirst().data()).get("issues");
            assertThat(asked.stream().<Object>map(each -> ((Map<?, ?>) each).get("asked")).toList())
                    .as("the asked ones come in the order asked, the others after them")
                    .containsExactly("old/app#1", "acme/app#12", "acme/app#1");
        }
    }

    @Test
    void manyIssuesAskedAreAnsweredInSeveralAnswersAndKeepTheirKeys() throws IOException {
        // Harm: a long answer of issues by reference is cut at the first answer.
        final Map<IssueRef, Issue> issues = new LinkedHashMap<>();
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
            assertThat(progress).as("it took several answers").hasSizeGreaterThan(1).endsWith(12);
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
                    .as("the comments, which took several answers")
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
        }
    }

    @Test
    void everyViewArrivesAFailureOfItsReadAsTheSameFailure() throws IOException {
        // Harm: one call answers a failure in a way the others do not.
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
    void anAdapterThatEchoesTheTokenInAnErrorOrABadAnswerIsScrubbedOnTheClientToo()
            throws IOException {
        // Harm: a misbehaving adapter puts the token into the exception its caller logs.
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("m.sock"))) {
            adapter.on(
                    Operation.WHOLE_BOARD,
                    (received, answering) ->
                            answering.error("Bogus", 500, Map.of("message", TOKEN)));
            adapter.on(
                    Operation.SCHEMA,
                    (received, answering) ->
                            answering.error(
                                    "NotFound",
                                    404,
                                    Map.of("what", TOKEN, "message", "no " + TOKEN)));
            adapter.on(
                    Operation.LABELS,
                    (received, answering) ->
                            answering.error("RateLimited", 503, Map.of("message", TOKEN)));
            final List<Throwable> thrown = new ArrayList<>();
            for (final View<?> view :
                    List.<View<?>>of(
                            new View.WholeBoard(),
                            new View.BoardSchema(),
                            new View.Labels(new ScopeRef("a/b")))) {
                try (HttpClient client = IssuesOverSocket.client(adapter.socket())) {
                    new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE).read(view);
                    thrown.add(new AssertionError("a read that did not fail"));
                } catch (RuntimeException ex) {
                    thrown.add(ex);
                }
            }
            assertThat(thrown.get(0))
                    .as("an error the contract does not declare")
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
    void anAnswerThatBreaksTheStreamRulesIsRefusedAsTheAdaptersFaultNotAsANullPointer()
            throws IOException {
        // Harm: a stream that lies about its count, token or end is believed and the board is
        // wrong.
        final Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("issues", List.of());
        ok.put("read", 0L);
        ok.put("continues", false);
        ok.put("token", "t");
        final Map<String, List<Map<String, Object>>> cases = new LinkedHashMap<>();
        cases.put("no continues", List.of(without(ok, "continues")));
        cases.put("no token on the last", List.of(without(ok, "token")));
        cases.put("a wrong count", List.of(with(ok, "read", 5L)));
        cases.put("no count", List.of(without(ok, "read")));
        cases.put("issues no list", List.of(with(ok, "issues", "x")));
        cases.put("a token before the end", List.of(with(ok, "continues", true), ok));
        cases.put(
                "the last still continues", List.of(with(without(ok, "token"), "continues", true)));
        cases.put("an answer after the one that ends it", List.of(without(ok, "token"), ok));
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("s.sock"))) {
            adapter.on(Operation.WHOLE_BOARD, streaming(List.of(ok)));
            assertThat(wholeBoard(adapter))
                    .as("the stream each case below breaks in one place")
                    .isEqualTo(new BoardContent(List.of(), new ChangeToken("t")));
            cases.forEach(
                    (name, answers) -> {
                        adapter.on(Operation.WHOLE_BOARD, streaming(answers));
                        assertThatThrownBy(() -> wholeBoard(adapter))
                                .as("a stream with %s", name)
                                .isInstanceOf(BuildReaderException.class);
                    });
        }
    }

    private static BoardContent wholeBoard(final HttpStandIn adapter) {
        try (HttpClient client = IssuesOverSocket.client(adapter.socket())) {
            return new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE)
                    .read(new View.WholeBoard());
        }
    }

    /** Sends each document as an answer others follow, and the final one as the last. */
    private static Script streaming(final List<Map<String, Object>> answers) {
        return (received, answering) -> {
            for (final Map<String, Object> each : answers.subList(0, answers.size() - 1)) {
                answering.more(each);
            }
            answering.last(answers.getLast());
        };
    }

    @Test
    void aTokenInAnAnswerToUnlistedOrIssuesIsRefused() throws IOException {
        // Harm: a caller reads on from a token that stands for no state of the board and misses
        // every change before it.
        final Map<String, Object> unlisted = new LinkedHashMap<>();
        unlisted.put("issues", List.of());
        unlisted.put("failed", Map.of());
        unlisted.put("read", 0L);
        unlisted.put("continues", false);
        final Map<String, Object> issues = new LinkedHashMap<>();
        issues.put("issues", List.of());
        issues.put("missing", List.of("a#1"));
        issues.put("read", 0L);
        issues.put("continues", false);
        final AtomicReference<Map<String, Object>> answer = new AtomicReference<>();
        final Script script = (received, answering) -> answering.last(answer.get());
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("k.sock"));
                HttpClient client = IssuesOverSocket.client(adapter.socket())) {
            adapter.on(Operation.UNLISTED, script).on(Operation.ISSUES, script);
            final InstalledIssueTracker tracker =
                    new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE);
            final View.Issues asked = new View.Issues(new IssueRef("a#1"));

            answer.set(unlisted);
            assertThat(tracker.read(new View.Unlisted()))
                    .as("unlisted without a token")
                    .isEqualTo(new UnlistedContent(List.of(), Map.of()));
            answer.set(with(unlisted, "token", "t"));
            assertThatThrownBy(() -> tracker.read(new View.Unlisted()))
                    .as("unlisted with a token")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("token");

            answer.set(issues);
            assertThat(tracker.read(asked))
                    .as("issues without a token")
                    .isEqualTo(new IssueSet(Map.of(), List.of(new IssueRef("a#1"))));
            answer.set(with(issues, "token", "t"));
            assertThatThrownBy(() -> tracker.read(asked))
                    .as("issues with a token")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("token");
        }
    }

    @Test
    void aTaskCallingTheIssuesInterfaceIsAnsweredNothingAndOpensNoTracker() throws IOException {
        // Harm: a task reads or writes the board with the forge token Porelo passed for its owner.
        final FakeTracker tracker = new FakeTracker();
        final List<BoardRef> opened = new CopyOnWriteArrayList<>();
        final IssuesService service =
                new IssuesService(
                        (access, board) -> {
                            opened.add(board);
                            return tracker;
                        });
        // An adapter's own server takes no source of callers, so the routes are served directly.
        try (HttpServer server =
                HttpServer.bind(
                        new HttpServer.Settings(
                                directory.resolve("s").resolve("t.sock"),
                                List.of(
                                        service.routes(
                                                IssuesOverSocket.description("read", "execute"))),
                                (channel, call) -> new Caller.Task("project", "task"),
                                null,
                                null,
                                Limits.LARGEST_ANSWER,
                                Limits.LARGEST_ANSWER,
                                System.err::println))) {
            Thread.ofPlatform().daemon().start(server);
            try (HttpClient client = IssuesOverSocket.client(server.socket())) {
                final InstalledIssueTracker installed =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE);
                assertThatThrownBy(() -> installed.read(new View.WholeBoard()))
                        .as("a read by a task")
                        .isInstanceOf(BuildReaderException.class);
            }
            try (HttpClient client = IssuesOverSocket.client(server.socket())) {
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
        final Map<String, Object> copy = new LinkedHashMap<>(map);
        copy.remove(key);
        return copy;
    }

    private static Map<String, Object> with(
            final Map<String, Object> map, final String key, final Object value) {
        final Map<String, Object> copy = new LinkedHashMap<>(map);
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
            final HttpClient client = rig.client();
            final Map<String, Object> noAccess = parameters();
            noAccess.remove("access");
            assertThat(refusedParameter(client, Operation.SCHEMA, noAccess))
                    .as("a call without its access")
                    .isEqualTo("access");
            final Map<String, Object> noToken = parameters();
            noToken.put("access", Map.of("api", "https://tracker.example/"));
            assertThat(refusedParameter(client, Operation.SCHEMA, noToken))
                    .as("an access without its token")
                    .startsWith("access");
            final Map<String, Object> badBatch = parameters();
            badBatch.put(
                    "batches",
                    List.of(Map.of("id", "b1", "expectations", List.of(), "commands", List.of())));
            badBatch.put("withinMillis", 1000);
            assertThat(refusedParameter(client, Operation.EXECUTE, badBatch))
                    .as("a batch without a command")
                    .isEqualTo("batches");
            final Map<String, Object> noTime = parameters();
            noTime.put(
                    "batches", List.of(IssuesWire.batch(IssuesExamples.batch("b1")).toDocument()));
            noTime.put("withinMillis", 0);
            assertThat(refusedParameter(client, Operation.EXECUTE, noTime))
                    .as("a write given no time")
                    .isEqualTo("withinMillis");
            final Map<String, Object> badSince = parameters();
            badSince.put("since", "line\nbreak");
            assertThat(refusedParameter(client, Operation.CHANGED_SINCE, badSince))
                    .as("a since token that is no plain text")
                    .isEqualTo("since");
            assertThat(rig.opened).as("no tracker was opened for any of them").isEmpty();
        }
    }

    /** The parameter a call is refused for, which must be all the refusal says. */
    private static String refusedParameter(
            final HttpClient client,
            final Operation operation,
            final Map<String, Object> parameters)
            throws IOException {
        final IssuesOverSocket.Sent sent = IssuesOverSocket.asked(client, operation, parameters);
        assertThat(sent.once().status()).as("the status of %s", operation).isEqualTo(422);
        final Map<String, Object> refusal = sent.document();
        assertThat(refusal)
                .as("the error of %s", operation)
                .containsEntry("error", "InvalidParameter");
        final Map<?, ?> said = (Map<?, ?>) refusal.get("parameters");
        assertThat(said.size()).as("what the error of %s says", operation).isEqualTo(1);
        return String.valueOf(said.get("parameter"));
    }

    @Test
    void aFunctionLeftOutAskedWithEmptyParametersIsNotSupportedNotInvalidParameter()
            throws IOException {
        // Harm: a caller that asks what an adapter serves is told its parameters are wrong, and
        // takes a function the adapter lacks for one it has.
        try (Rig rig = new Rig("read")) {
            final HttpClient client = rig.client();
            final Map<Operation, String> leftOut =
                    Map.of(
                            Operation.UNLISTED, "unlisted",
                            Operation.COMMENTS, "comments",
                            Operation.LABELS, "labels",
                            Operation.EXECUTE, "execute",
                            Operation.ATTACH, "attachments",
                            Operation.FETCH, "attachments");
            for (final Map.Entry<Operation, String> each : leftOut.entrySet()) {
                final IssuesOverSocket.Sent sent =
                        IssuesOverSocket.asked(client, each.getKey(), Map.of());
                assertThat(sent.once().status()).as("the status of %s", each).isEqualTo(501);
                assertThat(sent.document())
                        .as("the error of %s", each)
                        .containsEntry("error", "NotSupported")
                        .containsEntry("parameters", Map.of("function", each.getValue()));
            }
            assertThat(IssuesOverSocket.asked(client, Operation.SCHEMA, Map.of()).document())
                    .as("a function the adapter has, asked the same way")
                    .containsEntry("error", "InvalidParameter");
            assertThat(rig.opened).as("no tracker was opened for any of them").isEmpty();
        }
    }

    private static final IssueRef ISSUE = new IssueRef("acme/app#7");

    private static final URI ADDRESS = URI.create("https://tracker.example/files/a.zip");

    @Test
    void anAttachAndAFetchReachTheTrackerAsAskedAndTheirAnswersComeBack() throws IOException {
        // Harm: a file is taken from or written to another place than the caller named.
        try (Rig rig = new Rig()) {
            rig.tracker.transfer = () -> ADDRESS;
            assertThat(
                            rig.tracker()
                                    .attach(
                                            ISSUE,
                                            Path.of("/x/a b.png").toAbsolutePath(),
                                            "ä.png",
                                            "image/png"))
                    .as("the attachment's address")
                    .isEqualTo(ADDRESS);
            final FetchedAttachment fetched =
                    new FetchedAttachment("ä.zip", "application/zip", 5_000_000_000L);
            rig.tracker.transfer = () -> fetched;
            assertThat(rig.tracker().fetch(ISSUE, ADDRESS, Path.of("/x/new").toAbsolutePath()))
                    .as("what was fetched")
                    .isEqualTo(fetched);
            assertThat(rig.tracker.transfers)
                    .as("what the tracker was asked")
                    .containsExactly(
                            List.of(
                                    ISSUE,
                                    Path.of("/x/a b.png").toAbsolutePath(),
                                    "ä.png",
                                    "image/png"),
                            List.of(ISSUE, ADDRESS, Path.of("/x/new").toAbsolutePath()));
        }
    }

    @Test
    void aBoardThatTakesNoAttachmentsAnswersBothCallsNotSupportedNamingTheFunction()
            throws IOException {
        // Harm: a caller takes a board without attachments for one that failed, and tries again.
        try (Rig rig = new Rig()) {
            final InstalledIssueTracker tracker = rig.tracker();
            for (final ThrowingCallable each :
                    List.<ThrowingCallable>of(
                            () ->
                                    tracker.attach(
                                            ISSUE,
                                            Path.of("/x/a.png").toAbsolutePath(),
                                            "a.png",
                                            "image/png"),
                            () ->
                                    tracker.fetch(
                                            ISSUE, ADDRESS, Path.of("/x/new").toAbsolutePath()))) {
                assertThatThrownBy(each)
                        .isInstanceOfSatisfying(
                                FunctionNotSupported.class,
                                ex ->
                                        assertThat(ex.function())
                                                .as("the function that is missing")
                                                .isEqualTo("attachments"));
            }
        }
    }

    @Test
    void aPathThatOnlyBecomesNormalWhenReadReachesNoTracker() throws IOException {
        // Harm: a path is taken as another one than the caller checked.
        try (Rig rig = new Rig()) {
            for (final String path :
                    List.of("/x//a.png", "/x/a.png/", "/x/../a.png", "a.png", "")) {
                final Map<String, Object> asked = new java.util.HashMap<>(parameters());
                asked.putAll(
                        Map.of(
                                "issue", "acme/app#7",
                                "path", path,
                                "name", "a.png",
                                "contentType", "image/png"));
                assertThat(IssuesOverSocket.asked(rig.client(), Operation.ATTACH, asked).document())
                        .as("the answer to the path %s", path)
                        .containsEntry("error", "Invalid");
            }
            assertThat(rig.tracker.transfers).as("what the tracker was asked").isEmpty();
        }
    }

    @Test
    void anAttachWhoseAnswerNeverComesIsUnreachableWithItsOutcomeUnknown() throws IOException {
        // Harm: a caller is told that nothing was attached although it may have been.
        try (Rig rig = new Rig()) {
            final InstalledIssueTracker tracker = rig.tracker();
            rig.tracker.transfer =
                    () -> {
                        rig.clients.forEach(HttpClient::close);
                        return ADDRESS;
                    };
            assertThatThrownBy(
                            () ->
                                    tracker.attach(
                                            ISSUE,
                                            Path.of("/x/a.png").toAbsolutePath(),
                                            "a.png",
                                            "image/png"))
                    .isInstanceOfSatisfying(
                            TrackerException.class,
                            ex -> {
                                assertThat(ex.failure()).isInstanceOf(Failure.Unreachable.class);
                                assertThat(ex.failure().message()).contains("unknown");
                            });
        }
    }

    @Test
    void threeErrorsInARowArriveAsTheirFailuresOverOneConnection() throws IOException {
        // Harm: an answered error costs the connection, or its rest is read as the next call's
        // answer.
        final List<Failure> failures =
                List.of(
                        new Failure.NotFound("acme/board", "Gone"),
                        new Failure.RateLimited(Duration.ofSeconds(30), "Slow down"),
                        new Failure.Unreachable("Down"));
        try (Rig rig = new Rig()) {
            final InstalledIssueTracker tracker = rig.tracker();
            for (final Failure failure : failures) {
                rig.tracker.reads =
                        view -> {
                            throw new TrackerException(failure);
                        };
                assertThatThrownBy(() -> tracker.read(new View.WholeBoard()))
                        .as("the failure %s", failure)
                        .isInstanceOfSatisfying(
                                TrackerException.class,
                                thrown -> assertThat(thrown.failure()).isEqualTo(failure));
            }
            rig.tracker.reads = view -> new BoardContent(List.of(), new ChangeToken("t"));
            assertThat(tracker.read(new View.WholeBoard()).token())
                    .as("the call after them")
                    .isEqualTo(new ChangeToken("t"));
            assertThat(rig.connections).as("connections opened").hasValue(1);
        }
    }

    @Test
    void theBoardAndTheAccessOfEveryCallReachTheTrackerOpenedForIt() throws IOException {
        // Harm: a call is carried out on another board or with another token than the caller's.
        try (Rig rig = new Rig()) {
            rig.tracker.reads = view -> IssuesExamples.SCHEMA;
            rig.tracker().read(new View.BoardSchema());
            final Access nowhere = new Access(null, "other");
            rig.tracker(nowhere, new BoardRef("acme/other")).read(new View.BoardSchema());
            assertThat(rig.opened)
                    .as("each call opened the tracker with its own board and access")
                    .containsExactly(
                            Map.entry(ACCESS, BOARD),
                            Map.entry(nowhere, new BoardRef("acme/other")));
        }
    }
}
