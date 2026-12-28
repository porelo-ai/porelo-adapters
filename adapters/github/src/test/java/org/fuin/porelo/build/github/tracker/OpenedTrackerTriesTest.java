package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.fuin.porelo.forge.github.fake.Board;
import org.fuin.porelo.forge.github.fake.BoardGenerator;
import org.fuin.porelo.forge.github.fake.BoardShape;
import org.fuin.porelo.forge.github.fake.CostModel;
import org.fuin.porelo.forge.github.fake.Edits;
import org.fuin.porelo.forge.github.fake.FakeGitHub;
import org.fuin.porelo.forge.github.fake.Fault;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** The tracker a caller opens in its own process makes its clients itself. */
@Timeout(120)
class OpenedTrackerTriesTest {

    @Test
    void aReadThatFailsOnceAtEachClientIsSentAgainAndLoggedAndTheBoardIsRead(
            @TempDir final Path files) throws IOException {
        // Harm: the one way in past the adapter's own wiring reads without its retry and log.
        final Duration settled = Duration.ofSeconds(61);
        final Board board =
                BoardGenerator.generate(
                        "fake-org",
                        1,
                        BoardShape.real().scaled(3, 350),
                        7,
                        Clock.offset(Clock.systemUTC(), settled.negated()));
        Edits.advance(board, settled);
        final PrintStream before = System.err;
        final ByteArrayOutputStream printed = new ByteArrayOutputStream();
        System.setErr(new PrintStream(printed, true, StandardCharsets.UTF_8));
        try (FakeGitHub github = FakeGitHub.start(board, CostModel.measured().waiting(0.0))) {
            github.faults().next(1, "GET /repos/{owner}/{repo}/issues", Fault.BAD_GATEWAY);
            github.faults().next(1, "GraphQL ProjectItemValues", Fault.BAD_GATEWAY);
            final GitHubIssueTracker opened =
                    GitHubIssueTracker.open(
                            github.base(),
                            URI.create("https://github.com/"),
                            HttpClient.newBuilder()
                                    .followRedirects(HttpClient.Redirect.NEVER)
                                    .build(),
                            files,
                            () -> "fake-token",
                            new BoardRef("https://github.com/orgs/fake-org/projects/1"));

            assertThat(opened.read(new View.WholeBoard()).issues()).as("the board").isNotEmpty();
        } finally {
            System.setErr(before);
        }

        assertThat(printed.toString(StandardCharsets.UTF_8).lines())
                .as("one failed try at the REST and one at the GraphQL client")
                .filteredOn(line -> line.contains("try 1 of a read of GitHub failed"))
                .hasSize(2);
    }
}
