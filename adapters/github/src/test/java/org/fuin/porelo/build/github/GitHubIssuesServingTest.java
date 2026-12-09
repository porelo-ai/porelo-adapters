package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import org.fuin.porelo.forge.github.model.Label;
import org.fuin.porelo.issues.api.Access;
import org.fuin.porelo.issues.api.InstalledIssueTracker;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterProtocol;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkServer;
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
        try (VarlinkServer server =
                new VarlinkServer(directory.resolve("a.sock"), AdapterProtocol.INTERFACE)) {
            // As BuildMain registers it: with the describe main answers.
            reader.issues().register(server, reader.describe());
            Thread.ofPlatform().daemon().start(server);
            try (VarlinkClient client = new VarlinkClient(server.socketPath())) {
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
