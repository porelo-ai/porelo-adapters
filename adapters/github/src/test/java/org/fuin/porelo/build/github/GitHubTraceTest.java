package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.LockSupport;
import org.fuin.porelo.build.api.BuildServer;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.contracts.http.ClientCall;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.contracts.http.TraceContext;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubClient;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.GitHubThreads;
import org.fuin.porelo.forge.github.Strictness;
import org.fuin.porelo.forge.github.fake.Board;
import org.fuin.porelo.forge.github.fake.BoardGenerator;
import org.fuin.porelo.forge.github.fake.BoardShape;
import org.fuin.porelo.forge.github.fake.CostModel;
import org.fuin.porelo.forge.github.fake.Edits;
import org.fuin.porelo.forge.github.fake.FakeGitHub;
import org.fuin.porelo.forge.github.fake.Fault;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.InstalledIssueTracker;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The trace of a caller goes on through the served GitHub adapter to every request at GitHub. */
@Timeout(120)
class GitHubTraceTest {

    private static final String ORG = "fake-org";

    private static final URI WEB = URI.create("https://github.com/");

    private static final String TRACE = "0af7651916cd43dd8448eb211c80319c";

    private static final String CALLER = "b7ad6b7169203331";

    /** New in each run, so no cache an earlier run left is found. */
    private final String token = "planted-token-" + UUID.randomUUID();

    @TempDir Path directory;

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service("porelo-adapter-github", "1", Map.of(), System.err);

    private Board board;

    private FakeGitHub github;

    private BuildServer server;

    private HttpClient client;

    private InstalledIssueTracker tracker;

    @BeforeEach
    void serve() throws IOException {
        final Duration settled = Duration.ofSeconds(61);
        board =
                BoardGenerator.generate(
                        ORG,
                        1,
                        BoardShape.real().scaled(3, 350),
                        7,
                        Clock.offset(Clock.systemUTC(), settled.negated()));
        Edits.advance(board, settled);
        github = FakeGitHub.start(board, CostModel.measured().waiting(0.0));
        final GitHubReader reader =
                new GitHubReader(
                        limits -> clients(), Clock.systemUTC(), LimitFactors.DEFAULT, telemetry);
        server =
                new BuildServer(
                        reader,
                        directory.resolve("s").resolve("a.sock"),
                        List.of(reader.issues()),
                        routes -> telemetry.served(routes, true));
        Thread.ofPlatform().daemon().start(server::serve);
        client =
                HttpClient.of(
                        new HttpClient.Settings(server.socketPath(), Duration.ofSeconds(60), null),
                        operation -> new CallersCall());
        tracker =
                new InstalledIssueTracker(
                        client,
                        new Access(WEB, token),
                        new BoardRef(WEB + "orgs/" + ORG + "/projects/1"),
                        Duration.ofSeconds(60));
    }

    @AfterEach
    void stop() {
        client.close();
        server.close();
        github.close();
    }

    /** Harm: a slow call at GitHub cannot be found from the call that waited for it. */
    @Test
    void everyRequestOfAWholeReadAndAWriteStandsUnderItsCallInTheCallersTrace() {
        final BoardContent whole = tracker.read(new View.WholeBoard());
        final Issue issue =
                whole.issues().stream().filter(Issue::onBoard).findFirst().orElseThrow();
        tracker.execute(
                List.of(
                        new Batch(
                                new BatchId("one"),
                                List.of(
                                        new Command.AddComment(
                                                new CommandId("c"), issue.ref(), "A comment")))),
                Duration.ofMinutes(1));

        final List<TelemetryInMemory.FinishedSpan> spans = spansOf(2);
        final Map<String, TelemetryInMemory.FinishedSpan> byId = new HashMap<>();
        spans.forEach(each -> byId.put(each.spanId(), each));
        final List<TelemetryInMemory.FinishedSpan> requests =
                spans.stream()
                        .filter(each -> each.kind() == TelemetryInMemory.Kind.CLIENT)
                        .toList();
        assertThat(requests)
                .as("one span for each request GitHub served")
                .hasSameSizeAs(github.served());
        assertThat(requests.stream().map(each -> served(each, byId)).distinct())
                .as("the call each request stands under")
                .containsExactlyInAnyOrder("Issues/WholeBoard", "Issues/Execute");
        assertThat(spans)
                .as("every span of the adapter")
                .extracting(TelemetryInMemory.FinishedSpan::traceId)
                .containsOnly(TRACE);
        assertThat(spans)
                .as("the calls, straight under the caller's span")
                .filteredOn(each -> each.kind() == TelemetryInMemory.Kind.SERVER)
                .extracting(TelemetryInMemory.FinishedSpan::parentId)
                .containsOnly(CALLER);
    }

    /** Harm: an issue's words, a person's name or a token are sent to whoever runs a collector. */
    @Test
    void nothingOfAnIssueAndNoTokenLeavesOnAGoodPathOrAFailingOne() {
        final BoardContent before = tracker.read(new View.WholeBoard());
        final Issue issue =
                before.issues().stream().filter(Issue::onBoard).findFirst().orElseThrow();
        Edits.title(board, ORG + "/" + issue.ref().value(), "planted-title");
        Edits.comment(board, ORG + "/" + issue.ref().value(), "planted-comment");
        tracker.read(new View.Reload());
        tracker.read(new View.Comments(issue.ref()));
        tracker.execute(
                List.of(
                        new Batch(
                                new BatchId("planted-batch"),
                                List.of(
                                        new Command.SetBody(
                                                new CommandId("planted-command"),
                                                issue.ref(),
                                                "planted-body"),
                                        new Command.MoveTo(
                                                new CommandId("planted-move"),
                                                issue.ref(),
                                                "planted-column")))),
                Duration.ofMinutes(1));
        github.faults().next(1, "GraphQL Look", Fault.RATE_LIMIT);
        for (int refused = 0; refused < 2; refused++) {
            assertThatThrownBy(() -> tracker.read(new View.ChangedSince(before.token())))
                    .as("a poll refused for the rate, by GitHub and then by the adapter")
                    .isInstanceOf(TrackerException.class);
        }

        final List<String> planted = new ArrayList<>(List.of("planted", token, "/projects/1"));
        planted.add(issue.ref().value());
        before.issues()
                .forEach(
                        each -> {
                            planted.add(each.title());
                            planted.addAll(each.assignees());
                            if (each.author() != null) {
                                planted.add(each.author().name());
                            }
                        });
        spansOf(6);
        final String exported =
                telemetry.spans() + "\n" + telemetry.measures() + "\n" + telemetry.lines();
        assertThat(telemetry.lines()).as("log lines exported").isNotEmpty();
        assertThat(planted)
                .as("words of issues, tokens and addresses found in what is exported")
                .filteredOn(exported::contains)
                .isEmpty();
        assertThat(telemetry.spans())
                .as("the poll the adapter refused by itself")
                .anyMatch(each -> !each.events().isEmpty());
    }

    /**
     * {@return the spans, once so many calls ended: a call's span ends after its answer went out}
     */
    private List<TelemetryInMemory.FinishedSpan> spansOf(final int calls) {
        final long until = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (true) {
            final List<TelemetryInMemory.FinishedSpan> spans = telemetry.spans();
            final long ended =
                    spans.stream()
                            .filter(each -> each.kind() == TelemetryInMemory.Kind.SERVER)
                            .count();
            if (ended >= calls) {
                return spans;
            }
            assertThat(System.nanoTime()).as("time to wait for call %s", calls).isLessThan(until);
            LockSupport.parkNanos(Duration.ofMillis(10).toNanos());
        }
    }

    /** {@return the name of the call a span stands under, or how its way up ends} */
    private static String served(
            final TelemetryInMemory.FinishedSpan span,
            final Map<String, TelemetryInMemory.FinishedSpan> byId) {
        TelemetryInMemory.@Nullable FinishedSpan at = span;
        while (at != null && at.kind() != TelemetryInMemory.Kind.SERVER) {
            at = at.parentId() == null ? null : byId.get(at.parentId());
        }
        return at == null ? "no call: " + span.name() : at.name();
    }

    private GitHubClients clients() {
        final Http http =
                new Http(
                        java.net.http.HttpClient.newBuilder()
                                .followRedirects(java.net.http.HttpClient.Redirect.NEVER)
                                .build(),
                        telemetry.observer());
        return new GitHubClients() {
            @Override
            public GitHub forApi(final String api) {
                return forWeb(api);
            }

            @Override
            public GitHub forWeb(final String web) {
                return new GitHubClient(github.base(), WEB, http, Strictness.LENIENT)
                        .withListener(CallMeter::heard);
            }

            @Override
            public GitHubThreads threadsForWeb(final String web) {
                return new GitHubGraphQl(github.base(), http, Strictness.LENIENT);
            }

            @Override
            public GitHubProjects projectsForWeb(final String web) {
                return new GitHubGraphQl(github.base(), http, Strictness.LENIENT)
                        .withListener(CallMeter::heard);
            }
        };
    }

    /** A call of a caller whose own span is always the same. */
    private static final class CallersCall implements ClientCall {

        @Override
        public TraceContext trace() {
            return new TraceContext("00-" + TRACE + "-" + CALLER + "-01", null);
        }

        @Override
        public void ended(final @Nullable String error) {}
    }
}
