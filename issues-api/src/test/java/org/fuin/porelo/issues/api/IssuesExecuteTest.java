package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The write of the issues service, through a real socket, at its edges. */
class IssuesExecuteTest {

    private static final String TOKEN = "s3cr3t-marker";

    private static final Access ACCESS = new Access(URI.create("https://tracker.example/"), TOKEN);

    private static final BoardRef BOARD = new BoardRef("acme/board");

    private static final String IFACE = IssuesContract.ISSUES.varlinkInterface();

    private static final Duration PATIENCE = Duration.ofSeconds(20);

    @TempDir Path directory;

    @Test
    void anExecuteAnswerOutOfItsShapeLeavesEveryCommandUnknownAndNeverThrows() throws IOException {
        // Harm: a save the adapter wrote is thrown back as failed, and the caller writes it twice.
        final List<Batch> batches = List.of(IssuesExamples.batch("b1"), IssuesExamples.batch("b2"));
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("x.sock"), AdapterProtocol.INTERFACE)) {
            server.serving(IFACE, IssuesContract.idl());
            server.method(
                    IFACE,
                    "Execute",
                    Allowed.OWNER,
                    (caller, parameters, replies) ->
                            // Written as asked, then answered out of the interface's shape.
                            replies.last(Map.of("results", List.of("no result"))));
            Thread.ofPlatform().daemon().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final List<BatchResult> results =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE)
                                .execute(batches, Duration.ofMinutes(5));
                assertThat(results)
                        .as("a result for each batch, in order")
                        .extracting(BatchResult::batch)
                        .containsExactly(batches.get(0).id(), batches.get(1).id());
                for (int at = 0; at < results.size(); at++) {
                    final Batch batch = batches.get(at);
                    assertThat(results.get(at))
                            .as("nothing is claimed of what the adapter wrote")
                            .isInstanceOfSatisfying(
                                    BatchResult.Written.class,
                                    written ->
                                            assertThat(written.commands())
                                                    .as("every command unknown")
                                                    .hasSameSizeAs(batch.commands())
                                                    .allMatch(
                                                            each ->
                                                                    each
                                                                            instanceof
                                                                            CommandResult.Unknown));
                }
            }
        }
    }

    @Test
    void anExecuteAnswerBeyondOneMessageArrivesWholeAndAResultTooLargeComesWithoutItsIssues()
            throws IOException {
        // Harm: a save of many large issues that was written is answered by no readable reply, so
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
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("e.sock"), AdapterProtocol.INTERFACE)) {
            final AdapterDescription description =
                    AdapterDescription.of(
                                    "tracker",
                                    List.of(),
                                    AdapterDescription.Service.of(
                                            IssuesContract.ISSUES,
                                            List.of("token"),
                                            "read",
                                            "execute"))
                            .checked(List.of(IssuesContract.ISSUES));
            new IssuesService((access, board) -> new Answering(results))
                    .register(server, description);
            Thread.ofPlatform().daemon().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final List<BatchResult> answered =
                        new InstalledIssueTracker(client, ACCESS, BOARD, PATIENCE)
                                .execute(batches, Duration.ofMinutes(5));
                assertThat(answered.subList(0, 30))
                        .as("thirty results of 200 KB each, over 4 MiB in all, arrive as written")
                        .isEqualTo(results.subList(0, 30));
                assertThat(answered.get(30))
                        .as("the result too large for one reply")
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
