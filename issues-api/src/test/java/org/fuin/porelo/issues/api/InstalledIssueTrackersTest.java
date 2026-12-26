package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.ExtraService;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.contracts.adapter.issues.IssuesContract;
import org.fuin.porelo.contracts.adapter.issues.Operation;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.http.ClientCall;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.TraceContext;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.FetchedAttachment;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * The issue trackers of an adapter found in a catalog and started as an executable: a call reaches
 * the adapter and its answer comes back, an adapter whose process ended is started again, and a
 * write whose request is out is never cut by a close.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "starts its stand-in by a shell script; boards are not promised there")
class InstalledIssueTrackersTest {

    private static final Access ACCESS =
            new Access(URI.create("https://tracker.example/"), "marker-token");

    private static final BoardRef BOARD = new BoardRef("acme/board");

    /** The shortest times for an answer that the factors allow. */
    private static final LimitFactors HASTY = LimitFactors.parse("services=0.1");

    @TempDir Path directory;

    /**
     * The adapter {@code tracker} as the tests start it: a tracker that logs each call to the file
     * {@link #LOG} names, notes each start in it, ends its own process on the labels of the scope
     * {@code end/now}, breaks its line on those of {@code break/now} and after the first result of
     * a write whose first batch is {@code break}, takes {@link #SLOW} for a schema, and holds any
     * other write until the file {@link #RELEASE} names exists.
     */
    public static final class Served implements BuildReader {

        /** The environment variable naming the log file. */
        static final String LOG = "SERVED_LOG";

        /** The environment variable naming the file whose existence lets a write answer. */
        static final String RELEASE = "SERVED_RELEASE";

        /** The environment variable holding the name to show, unset for an adapter without one. */
        static final String NAMED = "SERVED_NAMED";

        /** What the log's name is followed by for the file of the traces. */
        static final String TRACES = ".traces";

        /** How long a schema takes: longer than {@link #HASTY} gives one answer of a stream. */
        static final Duration SLOW = Duration.ofSeconds(4);

        /**
         * Serves the tracker.
         *
         * @param arguments As every adapter takes them.
         */
        public static void main(final String[] arguments) {
            if (List.of(arguments).contains("serve")) {
                log("start");
            }
            BuildMain.run(
                    new Served(),
                    arguments,
                    List.of(noting(IssuesService.of((access, board) -> new Tracker()))));
        }

        /** The service with the trace of each call noted beside the log as it came on the wire. */
        private static ExtraService noting(final ExtraService service) {
            return new ExtraService() {
                @Override
                public Contract contract() {
                    return service.contract();
                }

                @Override
                public ContractRoutes routes(final AdapterDescription description) {
                    return service.routes(description)
                            .wrapped(
                                    (route, handler) ->
                                            (call, answers) -> {
                                                final TraceContext trace = call.trace();
                                                note(
                                                        Path.of(System.getenv(LOG) + TRACES),
                                                        route.operation().call()
                                                                + " "
                                                                + (trace == null
                                                                        ? "none"
                                                                        : trace.traceparent()));
                                                handler.handle(call, answers);
                                            });
                }
            };
        }

        @Override
        public AdapterDescription describe() {
            final AdapterDescription unnamed = unnamed();
            return System.getenv(NAMED) == null
                    ? unnamed
                    : unnamed.withFacts(
                            new ForgeFacts(
                                    List.of(),
                                    List.of(),
                                    null,
                                    null,
                                    List.of(),
                                    null,
                                    null,
                                    null,
                                    null,
                                    System.getenv(NAMED)));
        }

        private static AdapterDescription unnamed() {
            return AdapterDescription.of(
                    "tracker",
                    List.of(),
                    AdapterDescription.Service.of(
                            IssuesContract.CONTRACT,
                            List.of("token"),
                            "read",
                            "labels",
                            "execute",
                            "attachments"));
        }

        @Override
        public String head(final Target target, final String branch) {
            throw new UnsupportedOperationException("no build service is described");
        }

        @Override
        public Build build(final Target target, final String commit, final Build.Logs logs) {
            throw new UnsupportedOperationException("no build service is described");
        }

        static void log(final String line) {
            note(Path.of(System.getenv(LOG)), line);
        }

        private static void note(final Path file, final String line) {
            try {
                Files.writeString(
                        file,
                        line + "\n",
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }

        private static final class Tracker implements IssueTracker {

            @Override
            @SuppressWarnings("unchecked")
            public <R> R read(final View<R> view, final Progress progress) {
                if (view instanceof View.Labels labels) {
                    log("labels " + labels.scope().value());
                    if (labels.scope().value().equals("end/now")) {
                        Runtime.getRuntime().halt(3);
                    }
                    if (labels.scope().value().equals("break/now")) {
                        breakTheLineAtTheNextAnswer();
                    }
                    return (R) List.of(new Label("bug", "d73a4a", "A fault"));
                }
                if (view instanceof View.BoardSchema) {
                    log("schema");
                    pause(SLOW);
                    return (R) IssuesExamples.SCHEMA;
                }
                throw new UnsupportedOperationException("not asked in these tests");
            }

            /**
             * Has the connection of the call on this thread closed when its next answer is written,
             * with nothing of it sent: a channel closes under a thread interrupted as it writes.
             */
            private static void breakTheLineAtTheNextAnswer() {
                Thread.currentThread().interrupt();
            }

            @Override
            public URI attach(
                    final IssueRef issue, final Path file, final String name, final String type) {
                log("attach");
                awaitRelease();
                return URI.create("https://tracker.example/files/a.png");
            }

            @Override
            public FetchedAttachment fetch(
                    final IssueRef issue, final URI address, final Path into) {
                log("fetch");
                awaitRelease();
                return new FetchedAttachment("a.zip", "application/zip", 7);
            }

            private static void awaitRelease() {
                final Path release = Path.of(System.getenv(RELEASE));
                final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
                while (!Files.exists(release) && System.nanoTime() < end) {
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
            }

            private static void pause(final Duration time) {
                try {
                    Thread.sleep(time);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }

            @Override
            public List<BatchResult> execute(final List<Batch> batches, final Duration within) {
                log("execute");
                if (batches.getFirst().id().value().equals("break")) {
                    return new Breaking(batches);
                }
                awaitRelease();
                final List<BatchResult> results = new ArrayList<>();
                for (final Batch batch : batches) {
                    final List<CommandResult> done = new ArrayList<>();
                    for (final Command command : batch.commands()) {
                        done.add(new CommandResult.Done(command.id()));
                    }
                    results.add(
                            new BatchResult.Written(
                                    batch.id(), done, Map.of(), Map.of(), List.of()));
                }
                return results;
            }

            /**
             * The results of three batches, each but the last too large to share an answer: when
             * the service comes to the last one, the first was sent, and the line breaks at the
             * second.
             */
            private static final class Breaking extends AbstractList<BatchResult> {

                private final List<Batch> batches;

                Breaking(final List<Batch> batches) {
                    this.batches = batches;
                }

                @Override
                public BatchResult get(final int at) {
                    return new BatchResult.Written(
                            batches.get(at).id(),
                            List.of(),
                            Map.of(),
                            Map.of(),
                            at < 2 ? List.of(IssuesExamples.sized(at + 1, 700_000)) : List.of());
                }

                @Override
                public int size() {
                    return batches.size();
                }

                @Override
                public Iterator<BatchResult> iterator() {
                    final Iterator<BatchResult> all = super.iterator();
                    return new Iterator<>() {

                        private int given;

                        @Override
                        public boolean hasNext() {
                            return all.hasNext();
                        }

                        @Override
                        public BatchResult next() {
                            if (++given == 3) {
                                breakTheLineAtTheNextAnswer();
                            }
                            return all.next();
                        }
                    };
                }
            }
        }
    }

    @Test
    void aReadReachesTheInstalledAdapterAndItsAnswerComesBack() throws IOException {
        // Harm: a starter that reaches no adapter, or the wrong one, leaves the planner's board
        // empty.
        try (InstalledIssueTrackers trackers = trackers()) {
            final List<Label> labels =
                    trackers.open(ACCESS, BOARD).read(new View.Labels(new ScopeRef("acme/app")));

            assertThat(labels)
                    .as("the adapter's own answer arrives through the started process")
                    .extracting(Label::name)
                    .containsExactly("bug");
            assertThat(log())
                    .as("the call reached the adapter once, started once")
                    .containsExactly("start", "labels acme/app");
        }
    }

    @Test
    void anAdapterWhoseProcessEndedIsStartedAgainAtTheNextCall() throws IOException {
        // Harm: an adapter that ended once would leave every later poll unanswered until a restart.
        try (InstalledIssueTrackers trackers = trackers()) {
            final IssueTracker board = trackers.open(ACCESS, BOARD);
            assertThatThrownBy(() -> board.read(new View.Labels(new ScopeRef("end/now"))))
                    .as("the call whose adapter ended under it fails")
                    .isInstanceOf(RuntimeException.class);

            final List<Label> labels = board.read(new View.Labels(new ScopeRef("acme/app")));

            assertThat(labels).as("the next call is answered").hasSize(1);
            assertThat(log().stream().filter("start"::equals).count())
                    .as("the adapter was started a second time for the next call")
                    .isEqualTo(2);
        }
    }

    @Test
    void closeWaitsForAWriteWhoseRequestIsOutAndItsAnswerComesBack() throws Exception {
        // Harm: a stop that cuts a write already sent leaves its outcome unknown although it was
        // written, so the caller reads again or, worse, writes it twice.
        final InstalledIssueTrackers trackers = trackers();
        final IssueTracker board = trackers.open(ACCESS, BOARD);
        final CompletableFuture<List<BatchResult>> write =
                CompletableFuture.supplyAsync(
                        () -> board.execute(List.of(oneMove()), Duration.ofMinutes(5)));
        awaitLogged("execute");

        final CompletableFuture<Void> closing = CompletableFuture.runAsync(trackers::close);
        Thread.sleep(500);
        assertThat(closing.isDone()).as("close waits while a write is out").isFalse();

        Files.writeString(directory.resolve("release"), "go");
        final List<BatchResult> results = write.get(20, TimeUnit.SECONDS);
        closing.get(20, TimeUnit.SECONDS);

        assertThat(results)
                .as("the write's own answer came back, not an unknown outcome")
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.Written.class,
                        written ->
                                assertThat(written.commands())
                                        .containsExactly(
                                                new CommandResult.Done(new CommandId("c1"))));
    }

    @Test
    void aReadWhileAWriteIsOutLeavesBothAnsweredAndTheAdapterRunning() throws Exception {
        // Harm: a poll of the board while a write is out shares the write's connection, their
        // answers mix, the adapter is ended under the write, and every command comes back unknown
        // although it may have been written.
        try (InstalledIssueTrackers trackers = trackers()) {
            final IssueTracker board = trackers.open(ACCESS, BOARD);
            final CompletableFuture<List<BatchResult>> write =
                    CompletableFuture.supplyAsync(
                            () -> board.execute(List.of(oneMove()), Duration.ofMinutes(5)));
            awaitLogged("execute");
            final CompletableFuture<List<Label>> read =
                    CompletableFuture.supplyAsync(
                            () -> board.read(new View.Labels(new ScopeRef("acme/app"))));
            Thread.sleep(500);
            Files.writeString(directory.resolve("release"), "go");

            final List<BatchResult> results = write.get(30, TimeUnit.SECONDS);
            final List<Label> labels = read.get(30, TimeUnit.SECONDS);

            assertThat(results)
                    .as("the write's own answer came back, not an unknown outcome")
                    .singleElement()
                    .isInstanceOfSatisfying(
                            BatchResult.Written.class,
                            written ->
                                    assertThat(written.commands())
                                            .as("the move answered done")
                                            .containsExactly(
                                                    new CommandResult.Done(new CommandId("c1"))));
            assertThat(labels).as("the read beside the write answered").hasSize(1);
            assertThat(log().stream().filter("start"::equals).count())
                    .as("the adapter was started once and never ended between the two")
                    .isEqualTo(1);
        }
    }

    @Test
    void aReadIsAnsweredWhileATransferOfTheSameBoardIsStillRunning() throws Exception {
        // Harm: a large file stops the board's polls and saves for minutes.
        try (InstalledIssueTrackers trackers = trackers()) {
            final IssueTracker board = trackers.open(ACCESS, BOARD);
            final CompletableFuture<FetchedAttachment> fetch =
                    CompletableFuture.supplyAsync(
                            () ->
                                    board.fetch(
                                            new IssueRef("acme/app#7"),
                                            URI.create("https://tracker.example/files/a.zip"),
                                            directory.resolve("a.zip")));
            awaitLogged("fetch");

            final List<Label> labels =
                    CompletableFuture.supplyAsync(
                                    () -> board.read(new View.Labels(new ScopeRef("acme/app"))))
                            .get(10, TimeUnit.SECONDS);

            assertThat(labels).as("the read beside the transfer").hasSize(1);
            assertThat(fetch).as("the transfer").isNotDone();
            Files.writeString(directory.resolve("release"), "go");
            assertThat(fetch.get(30, TimeUnit.SECONDS).size()).as("its answer").isEqualTo(7);
        }
    }

    @Test
    void closeWaitsForAnAttachWhoseRequestIsOut() throws Exception {
        // Harm: a stop cuts an upload that is already sent, and nobody learns its address.
        final InstalledIssueTrackers trackers = trackers();
        final IssueTracker board = trackers.open(ACCESS, BOARD);
        final CompletableFuture<URI> attach =
                CompletableFuture.supplyAsync(
                        () ->
                                board.attach(
                                        new IssueRef("acme/app#7"),
                                        directory.resolve("a.png"),
                                        "a.png",
                                        "image/png"));
        awaitLogged("attach");

        final CompletableFuture<Void> closing = CompletableFuture.runAsync(trackers::close);
        Thread.sleep(500);
        assertThat(closing).as("close while the upload is out").isNotDone();
        Files.writeString(directory.resolve("release"), "go");

        assertThat(attach.get(30, TimeUnit.SECONDS))
                .as("the address of the upload")
                .isEqualTo(URI.create("https://tracker.example/files/a.png"));
        closing.get(30, TimeUnit.SECONDS);
    }

    @Test
    void anAttachThatNeverReachedTheAdapterIsNotSaidToBeUnknown() throws IOException {
        // Harm: a person looks for an upload that never happened, or does not try again.
        try (InstalledIssueTrackers trackers = trackers(HASTY)) {
            Files.writeString(
                    directory
                            .resolve("adapters")
                            .resolve("tracker")
                            .resolve(AdapterDirectory.EXECUTABLE),
                    "#!/bin/sh\nexit 3\n");

            final IssueTracker board = trackers.open(ACCESS, BOARD);
            assertThatThrownBy(() -> board.read(new View.Labels(new ScopeRef("end/now"))))
                    .as("the call whose adapter ended under it, which starts no more")
                    .isInstanceOf(RuntimeException.class);

            assertThatThrownBy(
                            () ->
                                    board.attach(
                                            new IssueRef("acme/app#7"),
                                            directory.resolve("a.png"),
                                            "a.png",
                                            "image/png"))
                    .isInstanceOfSatisfying(
                            TrackerException.class,
                            ex -> {
                                assertThat(ex.failure()).isInstanceOf(Failure.Unreachable.class);
                                assertThat(ex.failure().message()).contains("nothing was sent");
                            });
        }
    }

    @Test
    void aWriteWhoseTimeEndsInTheQueueOfItsBoardIsNeverSent() throws Exception {
        // Harm: a write sent after its caller gave it up is written a second time by the caller.
        try (InstalledIssueTrackers trackers = trackers()) {
            final IssueTracker board = trackers.open(ACCESS, BOARD);
            final CompletableFuture<List<BatchResult>> first =
                    CompletableFuture.supplyAsync(
                            () -> board.execute(List.of(oneMove()), Duration.ofMinutes(5)));
            awaitLogged("execute");

            final List<BatchResult> late =
                    CompletableFuture.supplyAsync(
                                    () ->
                                            trackers.open(ACCESS, BOARD)
                                                    .execute(
                                                            List.of(oneMove()),
                                                            Duration.ofMillis(300)))
                            .get(10, TimeUnit.SECONDS);
            Files.writeString(directory.resolve("release"), "go");
            first.get(30, TimeUnit.SECONDS);
            board.read(new View.Labels(new ScopeRef("acme/app")));

            assertThat(late)
                    .as("the write left waiting")
                    .singleElement()
                    .isInstanceOf(BatchResult.NotWritten.class);
            assertThat(log().stream().filter("execute"::equals).count())
                    .as("writes the adapter saw")
                    .isEqualTo(1);
        }
    }

    @Test
    void aLineThatBreaksOffLeavesTheWriteOfAnotherBoardWhole() throws Exception {
        // Harm: one board's broken answer ends the adapter under every other board's write, whose
        // outcome nobody then knows.
        try (InstalledIssueTrackers trackers = trackers()) {
            final IssueTracker board = trackers.open(ACCESS, BOARD);
            final IssueTracker other = trackers.open(ACCESS, new BoardRef("acme/other"));
            final CompletableFuture<List<BatchResult>> write =
                    CompletableFuture.supplyAsync(
                            () -> board.execute(List.of(oneMove()), Duration.ofMinutes(5)));
            awaitLogged("execute");

            assertThatThrownBy(() -> other.read(new View.Labels(new ScopeRef("break/now"))))
                    .as("the answer of the other board broke off, no failure of its tracker")
                    .isInstanceOf(RuntimeException.class)
                    .isNotInstanceOf(TrackerException.class);
            assertThat(other.read(new View.Labels(new ScopeRef("acme/app"))))
                    .as("the other board's next call, answered while the write is out")
                    .hasSize(1);
            assertThat(write.isDone()).as("the write still out").isFalse();
            Files.writeString(directory.resolve("release"), "go");

            assertThat(write.get(30, TimeUnit.SECONDS))
                    .as("the write's own answer")
                    .singleElement()
                    .isInstanceOfSatisfying(
                            BatchResult.Written.class,
                            written ->
                                    assertThat(written.commands())
                                            .containsExactly(
                                                    new CommandResult.Done(new CommandId("c1"))));
            assertThat(log().stream().filter("start"::equals).count())
                    .as("the adapter was started once")
                    .isEqualTo(1);
        }
    }

    @Test
    void aWriteAfterCloseIsRefusedAndNothingIsSent() throws IOException {
        // Harm: a write sent to an adapter being ended has an outcome nobody can learn.
        final InstalledIssueTrackers trackers = trackers();
        final IssueTracker board = trackers.open(ACCESS, BOARD);
        trackers.close();

        assertThatThrownBy(() -> board.execute(List.of(oneMove()), Duration.ofMinutes(5)))
                .as("a write after close is refused before it is sent")
                .isInstanceOfSatisfying(
                        TrackerException.class,
                        ex -> assertThat(ex.failure()).isInstanceOf(Failure.Unreachable.class));
        assertThat(log()).as("the adapter never saw the write").doesNotContain("execute");
    }

    @Test
    void aSchemaSlowerThanTheTimeForOneAnswerOfAStreamStillArrives() throws IOException {
        // Harm: a board whose tracker is slow to give its schema can never be opened, since a call
        // answered once has no beat to keep its caller waiting.
        assertThat(HASTY.call())
                .as("the time for one answer of a stream, which the schema must exceed")
                .isLessThan(Served.SLOW);
        try (InstalledIssueTrackers trackers = trackers(HASTY)) {
            assertThat(trackers.open(ACCESS, BOARD).read(new View.BoardSchema()))
                    .as("the schema of a slow tracker")
                    .isEqualTo(IssuesExamples.SCHEMA);
            assertThat(log()).as("asked once").containsExactly("start", "schema");
        }
    }

    @Test
    void aWriteBrokenAfterItsFirstResultClaimsNothingFalseAndTheBoardIsReadAfterwards()
            throws IOException {
        // Harm: what is left of a write's broken answer is read as the answer of the board's next
        // call, or a batch that may be written is reported not written and sent again.
        try (InstalledIssueTrackers trackers = trackers()) {
            final IssueTracker board = trackers.open(ACCESS, BOARD);
            final List<Batch> batches = List.of(oneMove("break"), oneMove("b2"), oneMove("b3"));

            final List<BatchResult> results = board.execute(batches, Duration.ofMinutes(5));

            assertThat(results)
                    .as("a result for each batch, none claimed not written")
                    .hasSize(3)
                    .allMatch(each -> each instanceof BatchResult.Written);
            assertThat(results.subList(1, 3))
                    .as("the batches whose results did not arrive")
                    .allSatisfy(
                            each ->
                                    assertThat(((BatchResult.Written) each).commands())
                                            .hasSize(1)
                                            .allMatch(one -> one instanceof CommandResult.Unknown));
            assertThat(board.read(new View.Labels(new ScopeRef("acme/app"))))
                    .as("the same board read afterwards")
                    .extracting(Label::name)
                    .containsExactly("bug");
            assertThat(log())
                    .as("the write sent once, to an adapter that kept running")
                    .containsExactly("start", "execute", "labels acme/app");
        }
    }

    /** Harm: what the adapter did for a caller stands in no trace of that caller, or in two. */
    @Test
    void aTracerIsAskedOnceForEachCallAndItsTraceReachesTheAdapter() throws IOException {
        final List<String> asked = new CopyOnWriteArrayList<>();
        final List<String> ended = new CopyOnWriteArrayList<>();
        final ClientTracer tracer =
                operation -> {
                    if (operation instanceof Operation) {
                        asked.add(operation.call());
                    }
                    final int span = asked.size();
                    return new ClientCall() {
                        @Override
                        public TraceContext trace() {
                            return new TraceContext(traceparent(span + 1), null);
                        }

                        @Override
                        public void ended(final @Nullable String error) {
                            if (operation instanceof Operation) {
                                ended.add(operation.call() + " " + error);
                            }
                        }
                    };
                };
        try (InstalledIssueTrackers trackers =
                new InstalledIssueTrackers(
                        "tracker",
                        catalog(null),
                        directory.resolve("t.sock"),
                        LimitFactors.DEFAULT,
                        tracer)) {
            final IssueTracker board = trackers.open(ACCESS, BOARD);
            Files.writeString(directory.resolve("release"), "go");
            board.read(new View.Labels(new ScopeRef("acme/app")));
            board.execute(List.of(oneMove()), Duration.ofMinutes(5));
        }

        assertThat(asked).as("asked once for each call").containsExactly("Labels", "Execute");
        assertThat(ended)
                .as("told the end of each, without an error")
                .containsExactly("Labels null", "Execute null");
        assertThat(traces())
                .as("the trace of each call as the adapter got it")
                .containsExactly("Labels " + traceparent(2), "Execute " + traceparent(3));
    }

    /**
     * Harm: an adapter is sent a trace nobody gave, so calls hang under a parent that never was.
     */
    @Test
    void withoutATracerNoTraceIsSent() throws IOException {
        try (InstalledIssueTrackers trackers = trackers()) {
            trackers.open(ACCESS, BOARD).read(new View.Labels(new ScopeRef("acme/app")));
        }

        assertThat(traces()).as("the call as the adapter got it").containsExactly("Labels none");
    }

    private static String traceparent(final int span) {
        return "00-0af7651916cd43dd8448eb211c80319c-%016x-01".formatted(span);
    }

    private List<String> traces() throws IOException {
        return Files.readAllLines(directory.resolve("log" + Served.TRACES));
    }

    /** Harm: a person is told the name of a program where they know the product by another. */
    @Test
    void theNameToShowIsTheDescribesAndAbsentWithoutOne() throws Exception {
        try (InstalledIssueTrackers named = trackers(LimitFactors.DEFAULT, "Tracker Pro")) {
            assertThat(named.displayName()).as("as the describe gives it").isEqualTo("Tracker Pro");
            assertThat(named.implementation()).as("the adapter's own name").isEqualTo("tracker");
        }
        try (InstalledIssueTrackers unnamed = trackers()) {
            assertThat(unnamed.displayName()).as("never made up").isNull();
        }
    }

    private static Batch oneMove() {
        return oneMove("b1");
    }

    private static Batch oneMove(final String id) {
        return new Batch(
                new BatchId(id),
                List.of(
                        new Command.MoveTo(
                                new CommandId("c1"), new IssueRef("acme/app#12"), "Done")));
    }

    private InstalledIssueTrackers trackers() throws IOException {
        return trackers(LimitFactors.DEFAULT);
    }

    private InstalledIssueTrackers trackers(final LimitFactors limits) throws IOException {
        return trackers(limits, null);
    }

    private InstalledIssueTrackers trackers(final LimitFactors limits, final @Nullable String named)
            throws IOException {
        return new InstalledIssueTrackers(
                "tracker", catalog(named), directory.resolve("t.sock"), limits);
    }

    /** The catalog holding the served adapter alone. */
    private AdapterDirectory catalog(final @Nullable String named) throws IOException {
        // By its real path: the temporary folder of macOS lies behind a link, which is refused.
        final Path catalog = directory.toRealPath().resolve("adapters");
        final Path home = catalog.resolve("tracker");
        Files.createDirectories(home);
        final Path executable = home.resolve(AdapterDirectory.EXECUTABLE);
        Files.writeString(
                executable,
                "#!/bin/sh\n"
                        + Served.LOG
                        + "='"
                        + directory.resolve("log")
                        + "' "
                        + Served.RELEASE
                        + "='"
                        + directory.resolve("release")
                        + "' "
                        + (named == null ? "" : Served.NAMED + "='" + named + "' ")
                        + "exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + Served.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        return new AdapterDirectory(List.of(catalog));
    }

    private List<String> log() throws IOException {
        final Path log = directory.resolve("log");
        return Files.exists(log) ? Files.readAllLines(log) : List.of();
    }

    private void awaitLogged(final String line) throws Exception {
        final long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (!log().contains(line)) {
            if (System.nanoTime() > end) {
                throw new AssertionError("The adapter never logged " + line + ": " + log());
            }
            Thread.sleep(20);
        }
    }
}
