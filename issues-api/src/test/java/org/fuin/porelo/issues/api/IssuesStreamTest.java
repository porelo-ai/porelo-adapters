package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.BuildServer;
import org.fuin.porelo.contracts.adapter.issues.CommentsAnswer;
import org.fuin.porelo.contracts.adapter.issues.ExecuteAnswer;
import org.fuin.porelo.contracts.adapter.issues.Operation;
import org.fuin.porelo.contracts.adapter.issues.WholeBoardAnswer;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.HttpClient.PlainEvent;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.FetchedAttachment;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How the issues service's calls stream between the adapter and the caller, at their edges. */
class IssuesStreamTest {

    private static final String TOKEN = "s3cr3t-marker";

    private static final Access ACCESS = new Access(URI.create("https://tracker.example/"), TOKEN);

    private static final BoardRef BOARD = new BoardRef("acme/board");

    private static final ScopeRef SCOPE = new ScopeRef("acme/app");

    @TempDir Path directory;

    @Test
    void aTrackerSlowerThanTheWaitForOneAnswerIsStillAnsweredWhole() throws Exception {
        // Harm: a first opening of a large board takes minutes; without an answer while the tracker
        // works the caller gives up after one answer's wait, and a batch written meanwhile reads
        // unknown.
        final Batch batch = IssuesExamples.batch("b1");
        final BatchResult result = done(batch);
        final IssueTracker slow =
                new IssueTracker() {
                    @Override
                    public <R> R read(final View<R> view, final Progress progress) {
                        pause(1500);
                        @SuppressWarnings("unchecked")
                        final R board = (R) new BoardContent(List.of(), new ChangeToken("t1"));
                        return board;
                    }

                    @Override
                    public List<BatchResult> execute(
                            final List<Batch> batches, final Duration within) {
                        pause(1500);
                        return List.of(result);
                    }
                };
        try (BuildServer server = served(new IssuesService((a, b) -> slow, ms(200)))) {
            try (HttpClient client = IssuesOverSocket.client(server.socketPath())) {
                final InstalledIssueTracker tracker =
                        new InstalledIssueTracker(client, ACCESS, BOARD, ms(700));
                assertThat(tracker.read(new View.WholeBoard()).token())
                        .as("the board read in 1.5 s with 0.7 s for each answer")
                        .isEqualTo(new ChangeToken("t1"));
                assertThat(tracker.execute(List.of(batch), Duration.ofMinutes(5)))
                        .as("the batch written in 1.5 s with 0.7 s for each answer")
                        .containsExactly(result);
            }
        }
    }

    @Test
    void aFetchWhoseCallerIsGoneIsStopped() throws Exception {
        // Harm: a file nobody waits for goes on filling the disk.
        final CountDownLatch asked = new CountDownLatch(1);
        final CountDownLatch stopped = new CountDownLatch(1);
        final IssueTracker endless =
                new IssueTracker() {
                    @Override
                    public <R> R read(final View<R> view, final Progress progress) {
                        throw new AssertionError("A read nobody expected: " + view);
                    }

                    @Override
                    public List<BatchResult> execute(
                            final List<Batch> batches, final Duration within) {
                        throw new AssertionError("A write nobody expected");
                    }

                    @Override
                    public FetchedAttachment fetch(
                            final IssueRef issue, final URI address, final Path into) {
                        asked.countDown();
                        try {
                            Thread.sleep(Duration.ofSeconds(30));
                        } catch (InterruptedException ex) {
                            stopped.countDown();
                        }
                        throw new IllegalStateException("stopped");
                    }
                };
        try (BuildServer server =
                        IssuesOverSocket.served(
                                directory.resolve("s").resolve("s.sock"),
                                new IssuesService((a, b) -> endless, ms(100)),
                                "read",
                                "attachments");
                HttpClient client = IssuesOverSocket.client(server.socketPath())) {
            final InstalledIssueTracker tracker =
                    new InstalledIssueTracker(client, ACCESS, BOARD, ms(5000));
            final Thread caller =
                    Thread.ofVirtual()
                            .start(
                                    () ->
                                            tracker.fetch(
                                                    new IssueRef("acme/app#7"),
                                                    URI.create("https://tracker.example/a"),
                                                    Path.of("/x/new").toAbsolutePath()));
            assertThat(asked.await(10, TimeUnit.SECONDS)).as("the fetch began").isTrue();
            client.close();
            assertThat(stopped.await(10, TimeUnit.SECONDS)).as("the fetch was stopped").isTrue();
            caller.join();
        }
    }

    @Test
    void theTrackersWorkOfAStreamedReadRunsInWhatTheCallsOwnThreadCarried() throws IOException {
        // Harm: the requests of a streamed read reach no trace, or the trace of another call.
        final ThreadLocal<String> context = new ThreadLocal<>();
        final List<String> handedOnBy = new CopyOnWriteArrayList<>();
        final List<String> workedIn = new CopyOnWriteArrayList<>();
        final IssueTracker tracker =
                new IssueTracker() {
                    @Override
                    public <R> R read(final View<R> view, final Progress progress) {
                        workedIn.add(String.valueOf(context.get()));
                        @SuppressWarnings("unchecked")
                        final R board = (R) new BoardContent(List.of(), new ChangeToken("t1"));
                        return board;
                    }

                    @Override
                    public List<BatchResult> execute(
                            final List<Batch> batches, final Duration within) {
                        throw new UnsupportedOperationException("not asked");
                    }
                };
        final IssuesService service =
                new IssuesService(
                        (a, b) -> {
                            workedIn.add("opened");
                            return tracker;
                        },
                        IssuesService.Lines.PRINTED,
                        work -> {
                            handedOnBy.add(Thread.currentThread().getName());
                            return () -> {
                                context.set("the call's");
                                work.run();
                            };
                        });
        try (BuildServer server = served(service);
                HttpClient client = IssuesOverSocket.client(server.socketPath())) {
            new InstalledIssueTracker(client, ACCESS, BOARD, ms(5000)).read(new View.WholeBoard());
        }
        assertThat(workedIn).as("what the read ran in").containsExactly("opened", "the call's");
        assertThat(handedOnBy)
                .as("asked once, on the call's thread and not on the one that works")
                .singleElement()
                .isNotEqualTo("issues-tracker-work");
    }

    @Test
    void aFailureThatQuotesAnIssueIsPrintedWholeAndHandedOnWithoutItsWords() throws IOException {
        // Harm: an issue's text or the lent token leaves the machine in a log line.
        final List<String> whole = new CopyOnWriteArrayList<>();
        final List<String> own = new CopyOnWriteArrayList<>();
        final IssueTracker failing =
                new IssueTracker() {
                    @Override
                    public <R> R read(final View<R> view, final Progress progress) {
                        throw new IllegalStateException("planted title, sent with " + TOKEN);
                    }

                    @Override
                    public List<BatchResult> execute(
                            final List<Batch> batches, final Duration within) {
                        return List.of();
                    }
                };
        final IssuesService service =
                new IssuesService(
                        (a, b) -> failing,
                        (printed, words) -> {
                            whole.add(printed);
                            own.add(words);
                        },
                        work -> work);
        try (BuildServer server = served(service);
                HttpClient client = IssuesOverSocket.client(server.socketPath())) {
            final InstalledIssueTracker tracker =
                    new InstalledIssueTracker(client, ACCESS, BOARD, ms(5000));
            assertThatThrownBy(() -> tracker.read(new View.WholeBoard()))
                    .as("the read that failed in the adapter")
                    .isInstanceOf(TrackerException.class);
        }
        assertThat(whole)
                .as("the line for this machine")
                .singleElement()
                .asString()
                .contains("planted title", "IllegalStateException")
                .doesNotContain(TOKEN);
        assertThat(own)
                .as("the line that may leave it")
                .singleElement()
                .asString()
                .contains("failed in the adapter", "IllegalStateException")
                .doesNotContain("planted", TOKEN);
    }

    @Test
    void theLinesOfResultsTheServiceCannotSendAreHandedOnWithoutTheCallersIds() throws IOException {
        // Harm: an id a caller chose leaves the machine in a log line.
        final List<CommandResult> tooMany = new ArrayList<>();
        for (int at = 0; at < 4000; at++) {
            tooMany.add(new CommandResult.Done(new CommandId("planted-" + at + "x".repeat(1000))));
        }
        for (final BatchResult result :
                List.of(
                        new BatchResult.Written(
                                new BatchId("planted-other"),
                                List.of(),
                                Map.of(),
                                Map.of(),
                                List.of()),
                        new BatchResult.Written(
                                new BatchId("planted-b1"),
                                tooMany,
                                Map.of(),
                                Map.of(),
                                List.of()))) {
            final List<String> whole = new CopyOnWriteArrayList<>();
            final List<String> own = new CopyOnWriteArrayList<>();
            final IssuesService service =
                    new IssuesService(
                            (a, b) -> answering(List.of(result)),
                            (printed, words) -> {
                                whole.add(printed);
                                own.add(words);
                            },
                            work -> work);
            try (BuildServer server = served(service);
                    HttpClient client = IssuesOverSocket.client(server.socketPath())) {
                new InstalledIssueTracker(client, ACCESS, BOARD, ms(20_000))
                        .execute(
                                List.of(IssuesExamples.batch("planted-b1")), Duration.ofMinutes(5));
            } catch (final TrackerException e) {
                // What the caller is told is another test's; here only the line counts.
            }
            assertThat(whole)
                    .as("the lines for this machine")
                    .anyMatch(each -> each.contains("planted-"));
            assertThat(own)
                    .as("the lines that may leave it")
                    .anyMatch(each -> each.startsWith("issues Execute: the "))
                    .noneMatch(each -> each.contains("planted"));
        }
    }

    @Test
    void anAnswerTheCallerCannotTakeGivesUpTheLine() {
        // Harm: the rest of a stream left on the connection is read as the next call's answer.
        final FakeLine line = new FakeLine();
        line.add(page(true), false);
        line.add(page(false), true);
        final InstalledIssueTracker tracker =
                new InstalledIssueTracker(
                        line, ACCESS, BOARD, ms(500), ms(500), ms(5000), ms(5000), 10);
        assertThatThrownBy(
                        () ->
                                tracker.read(
                                        new View.WholeBoard(),
                                        read -> {
                                            throw new IllegalStateException("the caller's own");
                                        }))
                .as("the caller's own failure comes back")
                .hasMessageContaining("the caller's own");
        assertThat(line.abandoned.get()).as("the line given up").isTrue();
    }

    @Test
    void aResultWhoseFailuresAloneExceedAnAnswerArrivesWithTheirWordsCut() throws IOException {
        // Harm: a batch the adapter wrote, whose failures say much, is answered Internal after the
        // write, and the caller loses what it knew of every command.
        final Batch batch = IssuesExamples.batch("b1");
        final List<CommandResult> commands = new ArrayList<>();
        for (int at = 0; at < 1500; at++) {
            commands.add(
                    new CommandResult.Failed(
                            new CommandId("c" + at), new Failure.Refused(null, "x".repeat(1000))));
        }
        final BatchResult result =
                new BatchResult.Written(batch.id(), commands, Map.of(), Map.of(), List.of());
        final IssueTracker tracker = answering(List.of(result));
        try (BuildServer server = served(new IssuesService((a, b) -> tracker))) {
            try (HttpClient client = IssuesOverSocket.client(server.socketPath())) {
                final List<BatchResult> answered =
                        new InstalledIssueTracker(client, ACCESS, BOARD, ms(20_000))
                                .execute(List.of(batch), Duration.ofMinutes(5));
                assertThat(answered.getFirst())
                        .as("1.5 MB of failures in one result")
                        .isInstanceOfSatisfying(
                                BatchResult.Written.class,
                                written ->
                                        assertThat(written.commands())
                                                .as("each command still failed, its words cut")
                                                .hasSize(1500)
                                                .allSatisfy(
                                                        each ->
                                                                assertThat(each)
                                                                        .as("a failed command")
                                                                        .isInstanceOfSatisfying(
                                                                                CommandResult.Failed
                                                                                        .class,
                                                                                failed ->
                                                                                        assertThat(
                                                                                                        failed.why()
                                                                                                                .message())
                                                                                                .as(
                                                                                                        "its words")
                                                                                                .hasSize(
                                                                                                        IssuesService
                                                                                                                .CUT_MESSAGE))));
            }
        }
    }

    @Test
    void aStreamWithoutEndIsCutAfterTheMostAnswersATrackerTakes() throws IOException {
        // Harm: an adapter that keeps answering never ends the call and fills the caller's memory.
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("x.sock"))) {
            adapter.on(
                    Operation.WHOLE_BOARD,
                    (received, answering) -> {
                        for (int at = 0; at < 50; at++) {
                            answering.more(page(true).toDocument());
                        }
                        answering.last(page(false).toDocument());
                    });
            try (HttpClient client = IssuesOverSocket.client(adapter.socket())) {
                final InstalledIssueTracker tracker =
                        new InstalledIssueTracker(
                                InstalledIssueTracker.connection(client),
                                ACCESS,
                                BOARD,
                                ms(5000),
                                ms(5000),
                                ms(5000),
                                ms(5000),
                                10);
                assertThatThrownBy(() -> tracker.read(new View.WholeBoard()))
                        .as("fifty-one answers where ten are the most")
                        .isInstanceOf(BuildReaderException.class)
                        .hasMessageContaining("too many times");
            }
        }
    }

    @Test
    void theLentTokenNeverReachesTheBytesTheAdapterSends() throws IOException {
        // Harm: a tracker that puts the forge's words in a failure sends the token over the socket,
        // where any log of the caller keeps it, even when the caller's own client scrubs it again.
        final Batch batch = IssuesExamples.batch("b1");
        final Failure leaking = new Failure.Refused(null, "refused with " + TOKEN);
        final IssueTracker tracker =
                new IssueTracker() {
                    @Override
                    public <R> R read(final View<R> view, final Progress progress) {
                        final Object answer =
                                switch (view) {
                                    case View.Unlisted unlisted ->
                                            new UnlistedContent(List.of(), Map.of(SCOPE, leaking));
                                    case View.ChangedSince since ->
                                            new Changes(
                                                    new ChangeToken("t2"),
                                                    List.of(),
                                                    List.of(),
                                                    false,
                                                    Map.of(SCOPE, leaking));
                                    default -> throw new IllegalStateException("broke on " + TOKEN);
                                };
                        @SuppressWarnings("unchecked")
                        final R typed = (R) answer;
                        return typed;
                    }

                    @Override
                    public List<BatchResult> execute(
                            final List<Batch> batches, final Duration within) {
                        return List.of(
                                new BatchResult.Written(
                                        batch.id(),
                                        List.of(
                                                new CommandResult.Failed(
                                                        new CommandId("c0"), leaking),
                                                new CommandResult.Partly(
                                                        new CommandId("c1"), leaking),
                                                new CommandResult.Unknown(
                                                        new CommandId("c2"), leaking)),
                                        Map.of(),
                                        Map.of(),
                                        List.of()));
                    }
                };
        final List<String> sent = new ArrayList<>();
        try (BuildServer server = served(new IssuesService((a, b) -> tracker))) {
            try (HttpClient client = IssuesOverSocket.client(server.socketPath())) {
                sent.add(rawly(client, Operation.UNLISTED, Map.of()));
                sent.add(rawly(client, Operation.CHANGED_SINCE, Map.of("since", "t1")));
                sent.add(rawly(client, Operation.WHOLE_BOARD, Map.of()));
                sent.add(
                        rawly(
                                client,
                                Operation.EXECUTE,
                                Map.of(
                                        "batches",
                                        List.of(IssuesWire.batch(batch).toDocument()),
                                        "withinMillis",
                                        1000)));
            }
        }
        assertThat(sent)
                .as("every answer and error the adapter sent, as the caller's socket read it")
                .hasSize(4)
                .allMatch(each -> each.contains("[token]"))
                .noneMatch(each -> each.contains(TOKEN));
    }

    @Test
    void twoCallsOnOneTrackerGoOneAfterTheOther() throws Exception {
        // Harm: two calls at once on one connection take each other's as their answers.
        final FakeLine line = new FakeLine();
        line.pause = 300;
        line.add(page(false), true);
        final InstalledIssueTracker tracker =
                new InstalledIssueTracker(
                        line, ACCESS, BOARD, ms(500), ms(500), ms(5000), ms(5000), 10);
        final Thread other = Thread.ofPlatform().start(() -> tracker.read(new View.WholeBoard()));
        tracker.read(new View.WholeBoard());
        other.join();
        assertThat(line.most.get()).as("calls on the line at once").isEqualTo(1);
    }

    @Test
    void aStreamBrokenAfterSomeResultsKeepsThemAndLeavesTheRestUnknown() {
        // Harm: the results that arrived are thrown away with the broken stream, or the batches
        // after them are claimed written or not written.
        final Batch first = IssuesExamples.batch("b1");
        final Batch second = IssuesExamples.batch("b2");
        final FakeLine line = new FakeLine();
        line.add(new ExecuteAnswer(List.of(IssuesWire.batchResult(done(first))), true), false);
        line.breakAfter = true;
        final List<BatchResult> results =
                new InstalledIssueTracker(
                                line, ACCESS, BOARD, ms(500), ms(500), ms(5000), ms(5000), 10)
                        .execute(List.of(first, second), Duration.ofMinutes(5));
        assertThat(results.getFirst()).as("the result that arrived").isEqualTo(done(first));
        assertThat(results.get(1))
                .as("the batch whose result did not arrive")
                .isInstanceOfSatisfying(
                        BatchResult.Written.class,
                        written ->
                                assertThat(written.commands())
                                        .as("every command unknown")
                                        .allMatch(each -> each instanceof CommandResult.Unknown));
        assertThat(line.abandoned.get()).as("the broken line given up").isTrue();
    }

    @Test
    void progressThatThrowsEndsTheReadAndNothingMoreIsAskedOnItsConnection() throws IOException {
        // Harm: a caller that gives a read up is told on, or the rest of the stream is read as the
        // answer of its next call.
        final IllegalStateException own = new IllegalStateException("the caller's own");
        final List<Integer> told = new ArrayList<>();
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("p.sock"));
                HttpClient client = IssuesOverSocket.client(adapter.socket())) {
            adapter.on(
                    Operation.WHOLE_BOARD,
                    (received, answering) -> {
                        answering.more(page(true).toDocument());
                        answering.more(page(true).toDocument());
                        answering.last(page(false).toDocument());
                    });
            final InstalledIssueTracker tracker =
                    new InstalledIssueTracker(client, ACCESS, BOARD, ms(5000));
            assertThatThrownBy(
                            () ->
                                    tracker.read(
                                            new View.WholeBoard(),
                                            read -> {
                                                told.add(read);
                                                throw own;
                                            }))
                    .as("the caller's own failure comes back")
                    .isSameAs(own);
            assertThat(told).as("the progress told, of three answers").containsExactly(0);
            assertThatThrownBy(() -> tracker.read(new View.WholeBoard()))
                    .as("a later call on the connection given up")
                    .isInstanceOf(BuildReaderException.class);
            assertThat(adapter.received()).as("the calls that reached the adapter").hasSize(1);
        }
    }

    @Test
    void aFailureAfterABeatArrivesAsThatFailureAndTheConnectionServesTheNextCall()
            throws IOException {
        // Harm: a rate limit met after ten seconds of work arrives as a broken stream, so the
        // caller asks again at once, or with the token in the words of the forge.
        final AtomicBoolean fails = new AtomicBoolean(true);
        final IssueTracker slow =
                new IssueTracker() {
                    @Override
                    public <R> R read(final View<R> view, final Progress progress) {
                        if (fails.get()) {
                            pause(700);
                            throw new TrackerException(
                                    new Failure.RateLimited(
                                            Duration.ofSeconds(30), "slow down " + TOKEN));
                        }
                        @SuppressWarnings("unchecked")
                        final R board = (R) new BoardContent(List.of(), new ChangeToken("t1"));
                        return board;
                    }

                    @Override
                    public List<BatchResult> execute(
                            final List<Batch> batches, final Duration within) {
                        throw new AssertionError("A write nobody expected");
                    }
                };
        final AtomicInteger connections = new AtomicInteger();
        try (BuildServer server = served(new IssuesService((a, b) -> slow, ms(100)));
                HttpClient client = IssuesOverSocket.client(server.socketPath(), connections)) {
            final IssuesOverSocket.Sent sent =
                    IssuesOverSocket.streamed(
                            client,
                            Operation.WHOLE_BOARD,
                            IssuesOverSocket.parameters(ACCESS, BOARD.value()));
            assertThat(sent.events())
                    .as("a beat came before the failure, which ends the stream")
                    .hasSizeGreaterThan(1)
                    .extracting(PlainEvent::name)
                    .startsWith("more")
                    .endsWith("error");
            assertThat(sent.text()).as("what the adapter sent").doesNotContain(TOKEN);

            final InstalledIssueTracker tracker =
                    new InstalledIssueTracker(client, ACCESS, BOARD, ms(5000));
            assertThatThrownBy(() -> tracker.read(new View.WholeBoard()))
                    .as("the read whose tracker failed after a beat")
                    .isInstanceOfSatisfying(
                            TrackerException.class,
                            thrown ->
                                    assertThat(thrown.failure())
                                            .isEqualTo(
                                                    new Failure.RateLimited(
                                                            Duration.ofSeconds(30),
                                                            "slow down [token]")));
            fails.set(false);
            assertThat(tracker.read(new View.WholeBoard()).token())
                    .as("the next call")
                    .isEqualTo(new ChangeToken("t1"));
            assertThat(connections).as("connections opened").hasValue(1);
        }
    }

    @Test
    void anAnswerWhoseContinuesContradictsItsEventIsRefused() throws IOException {
        // Harm: comments cut short, or sent on after their end, are taken for all there are.
        final View.Comments asked = new View.Comments(new IssueRef("a#1"));
        final Map<String, Object> continuing = new CommentsAnswer(List.of(), true).toDocument();
        final Map<String, Object> ending = new CommentsAnswer(List.of(), false).toDocument();
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("c.sock"))) {
            adapter.on(
                    Operation.COMMENTS,
                    (received, answering) -> {
                        answering.more(continuing);
                        answering.last(ending);
                    });
            assertThat(read(adapter, asked)).as("the stream as it should be").isEmpty();
            adapter.on(
                    Operation.COMMENTS,
                    (received, answering) -> {
                        answering.more(ending);
                        answering.last(ending);
                    });
            assertThatThrownBy(() -> read(adapter, asked))
                    .as("an answer others follow that says none does")
                    .isInstanceOf(BuildReaderException.class);
            adapter.on(Operation.COMMENTS, (received, answering) -> answering.last(continuing));
            assertThatThrownBy(() -> read(adapter, asked))
                    .as("a last answer that says another follows")
                    .isInstanceOf(BuildReaderException.class);
            final Map<String, Object> early = new LinkedHashMap<>(continuing);
            early.put("token", "t");
            adapter.on(
                    Operation.COMMENTS,
                    (received, answering) -> {
                        answering.more(early);
                        answering.last(ending);
                    });
            assertThatThrownBy(() -> read(adapter, asked))
                    .as("a token in an answer others follow")
                    .isInstanceOf(BuildReaderException.class)
                    .hasMessageContaining("token");
        }
    }

    // ---------------------------------------------------------------- helpers

    private static <R> R read(final HttpStandIn adapter, final View<R> view) {
        try (HttpClient client = IssuesOverSocket.client(adapter.socket())) {
            return new InstalledIssueTracker(client, ACCESS, BOARD, ms(5000)).read(view);
        }
    }

    private BuildServer served(final IssuesService service) {
        return IssuesOverSocket.served(
                directory.resolve("s").resolve("s.sock"), service, "read", "unlisted", "execute");
    }

    /** Asks for a stream and gives all that came back, answers or error, as text. */
    private static String rawly(
            final HttpClient client, final Operation operation, final Map<String, Object> extra)
            throws IOException {
        final Map<String, Object> parameters = IssuesOverSocket.parameters(ACCESS, BOARD.value());
        parameters.putAll(extra);
        return IssuesOverSocket.streamed(client, operation, parameters).text();
    }

    private static WholeBoardAnswer page(final boolean continues) {
        return new WholeBoardAnswer(List.of(), 0, continues, continues ? null : "t1");
    }

    private static BatchResult done(final Batch batch) {
        final List<CommandResult> commands = new ArrayList<>();
        for (final var command : batch.commands()) {
            commands.add(new CommandResult.Done(command.id()));
        }
        return new BatchResult.Written(batch.id(), commands, Map.of(), Map.of(), List.of());
    }

    private static IssueTracker answering(final List<BatchResult> results) {
        return new IssueTracker() {
            @Override
            public <R> R read(final View<R> view, final Progress progress) {
                throw new AssertionError("A read nobody expected: " + view);
            }

            @Override
            public List<BatchResult> execute(final List<Batch> batches, final Duration within) {
                return results;
            }
        };
    }

    private static Duration ms(final long millis) {
        return Duration.ofMillis(millis);
    }

    private static void pause(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(ex);
        }
    }

    /** A line that hands on the answers given, counting the calls on it at once. */
    private static final class FakeLine implements InstalledIssueTracker.Line {

        private final List<InstalledIssueTracker.Event<?>> events = new ArrayList<>();

        final AtomicBoolean abandoned = new AtomicBoolean();

        final AtomicInteger most = new AtomicInteger();

        private final AtomicInteger now = new AtomicInteger();

        long pause;

        boolean breakAfter;

        /** Adds an answer to what every call on the line is answered. */
        void add(final WireRecord answer, final boolean last) {
            events.add(
                    new InstalledIssueTracker.Event<>(
                            new HttpClient.Answered<>(
                                    answer, List.of(), answer.toDocument().keySet()),
                            last));
        }

        @Override
        public <A> A call(final String token, final InstalledIssueTracker.Asking<A> asking) {
            throw new AssertionError("No single call is expected");
        }

        @Override
        @SuppressWarnings("unchecked")
        public <A extends WireRecord> void stream(
                final String token,
                final boolean write,
                final InstalledIssueTracker.Streaming<A> streaming,
                final Consumer<InstalledIssueTracker.Event<A>> each) {
            most.accumulateAndGet(now.incrementAndGet(), Math::max);
            try {
                pause(pause);
                for (final InstalledIssueTracker.Event<?> event : events) {
                    each.accept((InstalledIssueTracker.Event<A>) event);
                }
                if (breakAfter) {
                    throw new UncheckedIOException(new IOException("the connection broke"));
                }
            } finally {
                now.decrementAndGet();
            }
        }

        @Override
        public void abandon() {
            abandoned.set(true);
        }
    }
}
