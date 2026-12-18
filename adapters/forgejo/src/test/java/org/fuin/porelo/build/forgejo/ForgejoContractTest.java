package org.fuin.porelo.build.forgejo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.contract.AdapterDescribeContract;
import org.fuin.porelo.build.contract.AdapterContract;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Exercises Forgejo's adapter as an installed executable through its build, review, directory and
 * administration services, its reader built on a fake Forgejo client that answers each published
 * case.
 */
class ForgejoContractTest extends AdapterContract {
    ForgejoContractTest() {
        super(ForgejoFakedAdapter.class, "forgejo");
    }

    /**
     * Reading, opening, a new thread, listing, closing and forking pull requests; neither a reply
     * nor resolving, approving or merging; every directory read but installations, which Forgejo
     * lacks; deploy keys and repository creation.
     */
    @Override
    protected AdapterDescription declared() {
        return AdapterDescription.of(
                        "forgejo",
                        List.of(
                                "https://<host>/",
                                "http://127.0.0.1:<port>/",
                                "http://[::1]:<port>/",
                                "http://localhost:<port>/"),
                        AdapterDescription.Service.of(
                                ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "open",
                                "thread-open",
                                "account",
                                "sign-in",
                                "list",
                                "close",
                                "fork"),
                        AdapterDescription.Service.of(
                                ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"),
                        AdapterDescription.Service.of(
                                ForgeContracts.DIRECTORY,
                                List.of("token"),
                                "profile",
                                "keys",
                                "membership",
                                "reach",
                                "reachable",
                                "repositories",
                                "revision"),
                        AdapterDescription.Service.of(
                                ForgeContracts.ADMIN,
                                List.of("token"),
                                "deploy-keys",
                                "repository-create"))
                .withFacts(
                        new ForgeFacts(
                                List.of(
                                        ".forgejo/workflows/",
                                        ".gitea/workflows/",
                                        ".github/workflows/",
                                        ".github/actions/"),
                                List.of(),
                                new ForgeFacts.RevocationHints(
                                        Map.of(),
                                        "in the instance's settings under Applications \u2192 Authorized OAuth2 Applications"),
                                "user/settings/keys",
                                List.of(new ForgeFacts.KnownHost("codeberg.org", "Codeberg"))));
    }

    @Override
    protected @Nullable Object expectedBuildAnswer(final String name) {
        return ForgejoScenes.expected(name);
    }

    /**
     * Holds the describe of the adapter as it ships, by the describe mode and over the socket, to
     * {@link #declared()}, and every function it leaves out to the typed answer, through the build
     * API's describe contract.
     */
    @Test
    void theDescribeIsTheDeclaredOne() throws Exception {
        Files.createDirectories(Path.of("target"));
        final Path scratch = Files.createTempDirectory(Path.of("target"), "d-");
        try {
            AdapterDescribeContract.check(
                    JavaExecutable.write(scratch, ForgejoReader.class), declared(), scratch);
        } finally {
            try (Stream<Path> paths = Files.walk(scratch)) {
                for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }
}
