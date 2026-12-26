package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.build.api.BuildServer;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.forge.github.model.Label;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.InstalledIssueTracker;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The issues service the GitHub adapter's main serves, read over a socket as Porelo reads it. */
class GitHubIssuesServingTest {

    private static final String WEB = "https://github.example.org/";

    private static final String TOKEN = "ghp_lentForThisCallOnly0123456789";

    @TempDir Path directory;

    @Test
    void theDescribedAdapterAnswersACommandsAndViewsReadOverItsSocket() throws Exception {
        // Harm: the adapter describes or serves another issues interface than the one the planner
        // asks, so every board read fails.
        final FakeClients clients = new FakeClients(WEB, WEB + "api/v3");
        clients.rest.labelsHeld.add(
                Models.of(Label.class, "name", "bug", "color", "d73a4a", "description", "broken"));
        final GitHubReader reader =
                new GitHubReader(limits -> clients, Clock.systemUTC(), LimitFactors.DEFAULT);
        // As BuildMain serves it: with the describe main answers.
        try (BuildServer server =
                new BuildServer(
                        reader,
                        directory.resolve("s").resolve("a.sock"),
                        List.of(reader.issues()))) {
            Thread.ofPlatform().daemon().start(server::serve);
            try (HttpClient client =
                    HttpClient.of(
                            new HttpClient.Settings(
                                    server.socketPath(), Duration.ofSeconds(20), null))) {
                final var labels =
                        new InstalledIssueTracker(
                                        client,
                                        new Access(URI.create(WEB), TOKEN),
                                        new BoardRef(WEB + "orgs/example-org/projects/1"),
                                        Duration.ofSeconds(20))
                                .read(
                                        new View.Labels(
                                                new ScopeRef(WEB + "example-org/example-repo")));
                assertThat(labels)
                        .as("the repository's label, read through the described issues service")
                        .extracting(org.fuin.porelo.issues.api.model.Label::name)
                        .containsExactly("bug");
            }
        }
    }
}
