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
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** How the issues service's calls stream between the adapter and the caller, at their edges. */
class IssuesStreamTest {

    private static final String TOKEN = "s3cr3t-marker";

    private static final Access ACCESS = new Access(URI.create("https://tracker.example/"), TOKEN);

    private static final BoardRef BOARD = new BoardRef("acme/board");

    private static final String IFACE = IssuesContract.ISSUES.varlinkInterface();

    private static final ScopeRef SCOPE = new ScopeRef("acme/app");

    @TempDir Path directory;

    @Test
    void aTrackerSlowerThanTheWaitForOneReplyIsStillAnsweredWhole() throws Exception {
        // Harm: a first opening of a large board takes minutes; without a reply while the tracker
        // works the caller gives up after one reply's wait, and a batch written meanwhile reads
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
        try (VarlinkServer server = served(new IssuesService((a, b) -> slow, ms(200)))) {
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final InstalledIssueTracker tracker =
                        new InstalledIssueTracker(client, ACCESS, BOARD, ms(700));
                assertThat(tracker.read(new View.WholeBoard()).token())
                        .as("the board read in 1.5 s with 0.7 s for each reply")
                        .isEqualTo(new ChangeToken("t1"));
                assertThat(tracker.execute(List.of(batch), Duration.ofMinutes(5)))
                        .as("the batch written in 1.5 s with 0.7 s for each reply")
                        .containsExactly(result);
            }
        }
    }

    @Test
    void aReplyTheCallerCannotTakeGivesUpTheLine() {
        // Harm: the rest of a stream left on the connection is read as the next call's answer.
        final FakeLine line = new FakeLine();
        line.replies.add(page(true));
        line.replies.add(page(false));
        final InstalledIssueTracker tracker =
                new InstalledIssueTracker(line, ACCESS, BOARD, ms(500), ms(5000), ms(5000), 10);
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
    void aResultWhoseFailuresAloneExceedAReplyArrivesWithTheirWordsCut() throws IOException {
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
        try (VarlinkServer server = served(new IssuesService((a, b) -> tracker))) {
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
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
    void aStreamWithoutEndIsCutAfterTheMostRepliesATrackerTakes() throws IOException {
        // Harm: an adapter that keeps answering never ends the call and fills the caller's memory.
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("x.sock"), AdapterProtocol.INTERFACE)) {
            server.serving(IFACE, IssuesContract.idl());
            server.method(
                    IFACE,
                    "WholeBoard",
                    Allowed.OWNER,
                    (caller, parameters, replies) -> {
                        for (int at = 0; at < 50; at++) {
                            replies.more(page(true));
                        }
                        replies.last(page(false));
                    });
            Thread.ofPlatform().daemon().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                final InstalledIssueTracker tracker =
                        new InstalledIssueTracker(
                                InstalledIssueTracker.connection(client),
                                ACCESS,
                                BOARD,
                                ms(5000),
                                ms(5000),
                                ms(5000),
                                10);
                assertThatThrownBy(() -> tracker.read(new View.WholeBoard()))
                        .as("fifty-one replies where ten are the most")
                        .isInstanceOf(BuildReaderException.class)
                        .hasMessageContaining("more than 10 replies");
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
        try (VarlinkServer server = served(new IssuesService((a, b) -> tracker))) {
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
                rawly(client, "Unlisted", Map.of(), sent);
                rawly(client, "ChangedSince", Map.of("since", "t1"), sent);
                rawly(client, "WholeBoard", Map.of(), sent);
                rawly(
                        client,
                        "Execute",
                        Map.of("batches", List.of(IssuesWire.batch(batch)), "withinMillis", 1000),
                        sent);
            }
        }
        assertThat(sent)
                .as("every reply and error the adapter sent, as the caller's socket read it")
                .hasSize(4)
                .noneMatch(each -> each.contains(TOKEN));
    }

    @Test
    void twoCallsOnOneTrackerGoOneAfterTheOther() throws Exception {
        // Harm: two calls at once on one connection take each other's replies as their answers.
        final FakeLine line = new FakeLine();
        line.pause = 300;
        line.replies.add(last());
        final InstalledIssueTracker tracker =
                new InstalledIssueTracker(line, ACCESS, BOARD, ms(500), ms(5000), ms(5000), 10);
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
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("results", List.of(IssuesWire.batchResult(done(first))));
        reply.put("continues", Boolean.TRUE);
        line.replies.add(reply);
        line.breakAfter = true;
        final List<BatchResult> results =
                new InstalledIssueTracker(line, ACCESS, BOARD, ms(500), ms(5000), ms(5000), 10)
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

    // ---------------------------------------------------------------- helpers

    private VarlinkServer served(final IssuesService service) throws IOException {
        final VarlinkServer server =
                new VarlinkServer(directory.resolve("s.sock"), AdapterProtocol.INTERFACE);
        final AdapterDescription description =
                AdapterDescription.of(
                                "tracker",
                                List.of(),
                                AdapterDescription.Service.of(
                                        IssuesContract.ISSUES,
                                        List.of("token"),
                                        "read",
                                        "unlisted",
                                        "execute"))
                        .checked(List.of(IssuesContract.ISSUES));
        service.register(server, description);
        Thread.ofPlatform().daemon().start(server);
        return server;
    }

    /** Asks a method with a plain client and keeps what came back, reply or error, as text. */
    private static void rawly(
            final VarlinkClient client,
            final String method,
            final Map<String, Object> extra,
            final List<String> sent) {
        final Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("access", IssuesWire.access(ACCESS));
        parameters.put("board", BOARD.value());
        parameters.putAll(extra);
        final StringBuilder text = new StringBuilder();
        try {
            client.callMore(
                    IFACE + "." + method,
                    parameters,
                    reply -> {
                        text.append(Json.write(reply));
                        return true;
                    },
                    ms(5000));
        } catch (VarlinkException ex) {
            text.append(ex.getErrorName())
                    .append(ex.getMessage())
                    .append(ex.getParameters() == null ? "" : Json.write(ex.getParameters()));
        }
        sent.add(text.toString());
    }

    private static Map<String, Object> page(final boolean continues) {
        final Map<String, Object> reply = new LinkedHashMap<>();
        reply.put("issues", List.of());
        reply.put("read", Long.valueOf(0));
        reply.put("continues", Boolean.valueOf(continues));
        if (!continues) {
            reply.put("token", "t1");
        }
        return reply;
    }

    private static Map<String, Object> last() {
        return page(false);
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

    /** A line that hands on the replies given, counting the calls on it at once. */
    private static final class FakeLine implements InstalledIssueTracker.Line {

        final List<Map<String, Object>> replies = new ArrayList<>();

        final AtomicBoolean abandoned = new AtomicBoolean();

        final AtomicInteger most = new AtomicInteger();

        private final AtomicInteger now = new AtomicInteger();

        long pause;

        boolean breakAfter;

        @Override
        public Map<String, Object> call(
                final String method,
                final Map<String, Object> parameters,
                final String token,
                final boolean write) {
            throw new AssertionError("No single call is expected");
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
            most.accumulateAndGet(now.incrementAndGet(), Math::max);
            try {
                pause(pause);
                for (final Map<String, Object> reply : replies) {
                    each.accept(reply);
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
