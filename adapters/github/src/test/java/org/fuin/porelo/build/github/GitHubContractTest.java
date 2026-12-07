package org.fuin.porelo.build.github;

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
import org.fuin.porelo.issues.api.IssuesContract;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Exercises GitHub's adapter as an installed executable on the fakes of each published case. */
class GitHubContractTest extends AdapterContract {

    GitHubContractTest() {
        super(GitHubFakedAdapter.class, "github");
    }

    /**
     * Reading, opening, a reply, a new thread, resolving, listing, closing and forking pull
     * requests, never approving or merging; every directory read but an organization's
     * repositories, which GitHub's client does not list; deploy keys and repository creation.
     */
    @Override
    protected AdapterDescription declared() {
        return AdapterDescription.of(
                        "github",
                        List.of(
                                "https://<host>/",
                                "ssh://git@<host>/",
                                "https://github.com/",
                                "ssh://git@github.com/"),
                        AdapterDescription.Service.of(
                                ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "open",
                                "comment",
                                "thread-open",
                                "thread-resolve",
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
                                "installation",
                                "revision"),
                        AdapterDescription.Service.of(
                                ForgeContracts.ADMIN,
                                List.of("token"),
                                "deploy-keys",
                                "repository-create"),
                        AdapterDescription.Service.of(
                                IssuesContract.ISSUES,
                                List.of("token"),
                                "read",
                                "create",
                                "edit",
                                "comment",
                                "board",
                                "labels",
                                "label-edit",
                                "account",
                                "sign-in"))
                .withFacts(
                        new ForgeFacts(
                                List.of(".github/workflows/", ".github/actions/"),
                                List.of(new ForgeFacts.ApiAlias("github.com", "api.github.com")),
                                new ForgeFacts.RevocationHints(
                                        Map.of(
                                                "Iv",
                                                "on GitHub under Settings \u2192 Applications \u2192 Authorized GitHub Apps",
                                                "Ov",
                                                "on GitHub under Settings \u2192 Applications \u2192 Authorized OAuth Apps"),
                                        "on GitHub under Settings \u2192 Applications \u2192 Authorized GitHub Apps, or Authorized OAuth Apps"),
                                "settings/keys",
                                List.of(
                                        new ForgeFacts.KnownHost(
                                                "githubusercontent.com", "GitHub"))));
    }

    /** The answer the case's scene holds. */
    @Override
    protected @Nullable Object expectedBuildAnswer(final String name) {
        return GitHubScenes.scene(name, null).expected();
    }

    /**
     * Holds the describe, by the describe mode and over the socket, to {@link #declared()}, and
     * every function it leaves out to the typed answer, through the build API's describe contract.
     */
    @Test
    void theDescribeIsTheDeclaredOne() throws Exception {
        Files.createDirectories(Path.of("target"));
        final Path scratch = Files.createTempDirectory(Path.of("target"), "d-");
        try {
            AdapterDescribeContract.check(
                    JavaExecutable.write(scratch, GitHubReader.class),
                    declared(),
                    scratch,
                    List.of(IssuesContract.ISSUES));
        } finally {
            try (Stream<Path> paths = Files.walk(scratch)) {
                for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }
}
