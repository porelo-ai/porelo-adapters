package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.BuildServer;
import org.fuin.porelo.contracts.adapter.issues.ExecuteAnswer;
import org.fuin.porelo.contracts.adapter.issues.Operation;
import org.fuin.porelo.contracts.adapter.issues.WholeBoardAnswer;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.standin.HttpStandIn;
import org.fuin.porelo.contracts.http.standin.Script;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The write of the issues service, through a real socket, at its edges. */
class IssuesExecuteTest {

    private static final String TOKEN = "s3cr3t-marker";

    private static final Access ACCESS = new Access(URI.create("https://tracker.example/"), TOKEN);

    private static final BoardRef BOARD = new BoardRef("acme/board");

    private static final Duration PATIENCE = Duration.ofSeconds(20);

    @TempDir Path directory;

    @Test
    void anExecuteAnswerOutOfItsShapeLeavesEveryCommandUnknownAndNeverThrows() throws IOException {
        // Harm: a save the adapter wrote is thrown back as failed, and the caller writes it twice.
        final List<Batch> batches = List.of(IssuesExamples.batch("b1"), IssuesExamples.batch("b2"));
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("x.sock"))) {
            adapter.on(
                    Operation.EXECUTE,
                    (received, answering) ->
                            // Written as asked, then answered out of the contract's shape.
                            answering.last(Map.of("results", List.of("no result"))));
            try (HttpClient client = IssuesOverSocket.client(adapter.socket())) {
                final List<BatchResult> results =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE)
                                .execute(batches, Duration.ofMinutes(5));
                assertThat(results)
                        .as("a result for each batch, in order")
                        .extracting(BatchResult::batch)
                        .containsExactly(batches.get(0).id(), batches.get(1).id());
                for (int at = 0; at < results.size(); at++) {
                    assertUnknown(results.get(at), batches.get(at));
                }
            }
        }
    }

    @Test
    void anExecuteAnswerBeyondOneMessageArrivesWholeAndAResultTooLargeComesWithoutItsIssues()
            throws IOException {
        // Harm: a save of many large issues that was written is answered by nothing readable, so
        // every command reads unknown and the caller cannot tell what stands.
        final List<Batch> batches = new ArrayList<>();
        final List<BatchResult> results = new ArrayList<>();
        for (int at = 0; at < 30; at++) {
            final Batch batch = IssuesExamples.batch("b" + at);
            batches.add(batch);
            results.add(written(batch, List.of(IssuesExamples.sized(at + 1, 200_000))));
        }
        final Batch huge = IssuesExamples.batch("huge");
        batches.add(huge);
        final List<Issue> many = new ArrayList<>();
        for (int at = 0; at < 8; at++) {
            many.add(IssuesExamples.sized(100 + at, 200_000));
        }
        results.add(written(huge, many));
        try (BuildServer server =
                served(new IssuesService((access, board) -> new Answering(results)))) {
            try (HttpClient client = IssuesOverSocket.client(server.socketPath())) {
                final List<BatchResult> answered =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE)
                                .execute(batches, Duration.ofMinutes(5));
                assertThat(answered.subList(0, 30))
                        .as("thirty results of 200 KB each, over 4 MiB in all, arrive as written")
                        .isEqualTo(results.subList(0, 30));
                assertThat(answered.get(30))
                        .as("the result too large for one answer")
                        .isInstanceOfSatisfying(
                                BatchResult.Written.class,
                                written -> {
                                    assertThat(written.commands())
                                            .as("every command's outcome kept")
                                            .isEqualTo(
                                                    ((BatchResult.Written) results.get(30))
                                                            .commands());
                                    assertThat(written.issues())
                                            .as("its issues left for a read by name")
                                            .isEmpty();
                                });
            }
        }
    }

    @Test
    void aBreakAfterTheFirstBatchsResultKeepsItAndTheBoardIsReadAfterwards() throws IOException {
        // Harm: a batch known to be written reads unknown, or what was left of the broken answer
        // is read as the board.
        final Batch first = IssuesExamples.batch("b1");
        final Batch second = IssuesExamples.batch("b2");
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("b.sock"))) {
            adapter.on(
                            Operation.EXECUTE,
                            (received, answering) -> {
                                answering.more(answer(true, first));
                                answering.breakOff();
                            })
                    .on(
                            Operation.WHOLE_BOARD,
                            (received, answering) ->
                                    answering.last(
                                            new WholeBoardAnswer(List.of(), 0, false, "t1")
                                                    .toDocument()));
            try (HttpClient client = IssuesOverSocket.client(adapter.socket())) {
                final List<BatchResult> results =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE)
                                .execute(List.of(first, second), Duration.ofMinutes(5));
                assertThat(results).as("a result for each batch").hasSize(2);
                assertThat(results.getFirst())
                        .as("the result that arrived")
                        .isEqualTo(written(first, List.of()));
                assertUnknown(results.get(1), second);
            }
            // The broken connection is given up for good; its caller opens the board again.
            try (HttpClient client = IssuesOverSocket.client(adapter.socket())) {
                assertThat(
                                new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE)
                                        .read(new View.WholeBoard())
                                        .token())
                        .as("the board read afterwards")
                        .isEqualTo(new ChangeToken("t1"));
            }
        }
    }

    @Test
    void aBreakBeforeTheFirstResultOrInsideOneLeavesWhatDidNotArriveUnknownAndIsSentOnce()
            throws IOException {
        // Harm: a write whose answer broke off is sent a second time, or a batch that may be
        // written is reported not written.
        final Batch first = IssuesExamples.batch("b1");
        final Batch second = IssuesExamples.batch("b2");
        final String event = Json.write(answer(true, second));
        final Map<String, Script> breaks =
                Map.of(
                        "before the first event",
                        (received, answering) -> answering.breakOff(),
                        "inside the first event",
                        (received, answering) ->
                                answering.breakOffInEvent("more", event, event.length() / 2));
        for (final Map.Entry<String, Script> each : breaks.entrySet()) {
            final List<BatchResult> results = brokenWrite(each.getValue(), first, second);
            assertThat(results).as("a result for each batch, broken %s", each.getKey()).hasSize(2);
            assertUnknown(results.get(0), first);
            assertUnknown(results.get(1), second);
        }
        final List<BatchResult> results =
                brokenWrite(
                        (received, answering) -> {
                            answering.more(answer(true, first));
                            answering.breakOffInEvent("more", event, event.length() / 2);
                        },
                        first,
                        second);
        assertThat(results).as("a result for each batch, broken inside the second").hasSize(2);
        assertThat(results.getFirst())
                .as("the result that arrived whole")
                .isEqualTo(written(first, List.of()));
        assertUnknown(results.get(1), second);
    }

    private List<BatchResult> brokenWrite(final Script script, final Batch... batches)
            throws IOException {
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("w.sock"));
                HttpClient client = IssuesOverSocket.client(adapter.socket())) {
            adapter.on(Operation.EXECUTE, script);
            final List<BatchResult> results =
                    new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE)
                            .execute(List.of(batches), Duration.ofMinutes(5));
            assertThat(adapter.received()).as("how often the write was sent").hasSize(1);
            return results;
        }
    }

    @Test
    void aWriteAfterTheAdapterClosedTheConnectionIsSentOnceAndAnswered() throws IOException {
        // Harm: a write never sent, since its connection was closed while nothing was asked, reads
        // unknown, and its caller looks for what cannot be there.
        final Batch batch = IssuesExamples.batch("b1");
        final Path socket = directory.resolve("r.sock");
        final Script board =
                (received, answering) ->
                        answering.last(
                                new WholeBoardAnswer(List.of(), 0, false, "t1").toDocument());
        final AtomicInteger connections = new AtomicInteger();
        try (HttpClient client = IssuesOverSocket.client(socket, connections)) {
            final InstalledIssueTracker tracker =
                    new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE);
            try (HttpStandIn adapter = HttpStandIn.at(socket)) {
                adapter.on(Operation.WHOLE_BOARD, board);
                tracker.read(new View.WholeBoard());
            }
            try (HttpStandIn adapter = HttpStandIn.at(socket)) {
                adapter.on(
                        Operation.EXECUTE,
                        (received, answering) -> answering.last(answer(false, batch)));
                assertThat(tracker.execute(List.of(batch), Duration.ofMinutes(5)))
                        .as("the write after the connection was closed")
                        .containsExactly(written(batch, List.of()));
                assertThat(adapter.received()).as("how often the write was sent").hasSize(1);
            }
        }
        assertThat(connections).as("connections opened, one for each adapter").hasValue(2);
    }

    @Test
    void aWriteRefusedForItsParametersIsNotWrittenAndTheConnectionServesTheNextCall()
            throws IOException {
        // Harm: a write refused before the tracker was opened reads unknown, so its caller looks
        // for what was never written, or the refusal costs the connection.
        final Batch batch = IssuesExamples.batch("b1");
        final List<BatchResult> results = List.of(written(batch, List.of()));
        final List<BoardRef> opened = new CopyOnWriteArrayList<>();
        final AtomicInteger connections = new AtomicInteger();
        final IssuesService service =
                new IssuesService(
                        (access, board) -> {
                            opened.add(board);
                            return new Answering(results);
                        });
        try (BuildServer server = served(service);
                HttpClient client = IssuesOverSocket.client(server.socketPath(), connections)) {
            final InstalledIssueTracker tracker =
                    new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE);
            assertThat(tracker.execute(List.of(batch), Duration.ofDays(2)))
                    .as("a write given more time than the service takes")
                    .singleElement()
                    .isInstanceOfSatisfying(
                            BatchResult.NotWritten.class,
                            not -> {
                                assertThat(not.batch()).as("the batch").isEqualTo(batch.id());
                                assertThat(not.why())
                                        .as("why nothing was written")
                                        .isInstanceOf(Failure.Invalid.class);
                            });
            assertThat(opened).as("trackers opened for the refused write").isEmpty();
            assertThat(tracker.execute(List.of(batch), Duration.ofMinutes(5)))
                    .as("the next write")
                    .isEqualTo(results);
            assertThat(connections).as("connections opened").hasValue(1);
        }
    }

    @Test
    void resultsAfterTheAnswerThatEndsThemAreRefusedAndTheConnectionGivenUp() throws IOException {
        // Harm: results an adapter sends past its own end, or an end it takes back, are believed
        // and the batch is reported written on its word.
        final Batch first = IssuesExamples.batch("b1");
        final Batch second = IssuesExamples.batch("b2");
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("c.sock"))) {
            adapter.on(
                    Operation.EXECUTE,
                    (received, answering) -> {
                        answering.more(answer(false, first));
                        answering.last(answer(false, second));
                    });
            try (HttpClient client = IssuesOverSocket.client(adapter.socket())) {
                final InstalledIssueTracker tracker =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE);
                final List<BatchResult> results =
                        tracker.execute(List.of(first, second), Duration.ofMinutes(5));
                assertThat(results).as("a result for each batch").hasSize(2);
                assertUnknown(results.get(1), second);
                assertGivenUp(tracker, adapter);
            }
        }
        try (HttpStandIn adapter = HttpStandIn.at(directory.resolve("d.sock"))) {
            adapter.on(
                    Operation.EXECUTE,
                    (received, answering) -> answering.last(answer(true, first)));
            try (HttpClient client = IssuesOverSocket.client(adapter.socket())) {
                final InstalledIssueTracker tracker =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE);
                final List<BatchResult> results =
                        tracker.execute(List.of(first, second), Duration.ofMinutes(5));
                assertThat(results).as("a result for each batch").hasSize(2);
                assertUnknown(results.get(1), second);
                assertGivenUp(tracker, adapter);
            }
        }
    }

    /** A later call fails and never reaches the adapter, which saw the write alone. */
    private static void assertGivenUp(
            final InstalledIssueTracker tracker, final HttpStandIn adapter) {
        assertThatThrownBy(() -> tracker.read(new View.WholeBoard()))
                .as("a later call on the connection given up")
                .isInstanceOf(BuildReaderException.class);
        assertThat(adapter.received()).as("the calls that reached the adapter").hasSize(1);
    }

    /** Nothing is claimed of a batch whose result did not arrive. */
    private static void assertUnknown(final BatchResult result, final Batch batch) {
        assertThat(result.batch()).as("the batch of the result").isEqualTo(batch.id());
        assertThat(result)
                .as("nothing is claimed of what the adapter wrote")
                .isInstanceOfSatisfying(
                        BatchResult.Written.class,
                        written ->
                                assertThat(written.commands())
                                        .as("every command unknown")
                                        .hasSameSizeAs(batch.commands())
                                        .allMatch(each -> each instanceof CommandResult.Unknown));
    }

    private BuildServer served(final IssuesService service) {
        return IssuesOverSocket.served(
                directory.resolve("s").resolve("e.sock"), service, "read", "execute");
    }

    /** One answer of the stream, with the result of a batch written whole. */
    private static Map<String, Object> answer(final boolean continues, final Batch batch) {
        return new ExecuteAnswer(
                        List.of(IssuesWire.batchResult(written(batch, List.of()))), continues)
                .toDocument();
    }

    private static BatchResult written(final Batch batch, final List<Issue> issues) {
        final List<CommandResult> commands = new ArrayList<>();
        for (final Command command : batch.commands()) {
            commands.add(new CommandResult.Done(command.id()));
        }
        return new BatchResult.Written(batch.id(), commands, Map.of(), Map.of(), issues);
    }

    /** A tracker whose every write answers the results given. */
    private record Answering(List<BatchResult> results) implements IssueTracker {

        @Override
        public <R> R read(final View<R> view, final Progress progress) {
            throw new AssertionError("A read nobody expected: " + view);
        }

        @Override
        public List<BatchResult> execute(final List<Batch> batches, final Duration within) {
            return results;
        }
    }
}
