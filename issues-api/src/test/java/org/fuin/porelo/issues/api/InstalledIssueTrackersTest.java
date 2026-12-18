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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The issue trackers of an adapter found in a catalog and started as an executable: a call reaches
 * the adapter and its answer comes back, an adapter whose process ended is started again, and a
 * write whose request is out is never cut by a close.
 */
class InstalledIssueTrackersTest {

    private static final Access ACCESS =
            new Access(URI.create("https://tracker.example/"), "marker-token");

    private static final BoardRef BOARD = new BoardRef("acme/board");

    @TempDir Path directory;

    /**
     * The adapter {@code tracker} as the tests start it: a tracker that logs each call to the file
     * {@link #LOG} names, notes each start in it, ends its own process on the labels of the scope
     * {@code end/now}, breaks its line on those of {@code break/now}, and holds a write until the
     * file {@link #RELEASE} names exists.
     */
    public static final class Served implements BuildReader {

        /** The environment variable naming the log file. */
        static final String LOG = "SERVED_LOG";

        /** The environment variable naming the file whose existence lets a write answer. */
        static final String RELEASE = "SERVED_RELEASE";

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
                    List.of(IssuesService.of((access, board) -> new Tracker())));
        }

        @Override
        public AdapterDescription describe() {
            return AdapterDescription.of(
                    "tracker",
                    List.of(),
                    AdapterDescription.Service.of(
                            IssuesContract.ISSUES, List.of("token"), "read", "labels", "execute"));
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
            try {
                Files.writeString(
                        Path.of(System.getenv(LOG)),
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
                        // More than one message may hold: the caller's side gives its line up.
                        return (R) List.of(new Label("bug", "d73a4a", "x".repeat(20_000_000)));
                    }
                    return (R) List.of(new Label("bug", "d73a4a", "A fault"));
                }
                throw new UnsupportedOperationException("not asked in these tests");
            }

            @Override
            public List<BatchResult> execute(
                    final List<Batch> batches, final java.time.Duration within) {
                log("execute");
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
                        () -> board.execute(List.of(oneMove()), java.time.Duration.ofMinutes(5)));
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
        // replies mix, the adapter is ended under the write, and every command comes back unknown
        // although it may have been written.
        try (InstalledIssueTrackers trackers = trackers()) {
            final IssueTracker board = trackers.open(ACCESS, BOARD);
            final CompletableFuture<List<BatchResult>> write =
                    CompletableFuture.supplyAsync(
                            () ->
                                    board.execute(
                                            List.of(oneMove()), java.time.Duration.ofMinutes(5)));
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
                    .as("the answer of the other board broke off")
                    .isInstanceOf(RuntimeException.class);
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

        assertThatThrownBy(() -> board.execute(List.of(oneMove()), java.time.Duration.ofMinutes(5)))
                .as("a write after close is refused before it is sent")
                .isInstanceOfSatisfying(
                        TrackerException.class,
                        ex -> assertThat(ex.failure()).isInstanceOf(Failure.Unreachable.class));
        assertThat(log()).as("the adapter never saw the write").doesNotContain("execute");
    }

    private static Batch oneMove() {
        return new Batch(
                new BatchId("b1"),
                List.of(
                        new Command.MoveTo(
                                new CommandId("c1"), new IssueRef("acme/app#12"), "Done")));
    }

    private InstalledIssueTrackers trackers() throws IOException {
        final Path catalog = directory.resolve("adapters");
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
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + Served.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"));
        return new InstalledIssueTrackers(
                "tracker",
                new AdapterDirectory(List.of(catalog)),
                directory.resolve("t.sock"),
                LimitFactors.DEFAULT);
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
