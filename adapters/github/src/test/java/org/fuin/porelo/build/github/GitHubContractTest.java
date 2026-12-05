package org.fuin.porelo.build.github;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.contract.AdapterDescribeContract;
import org.fuin.porelo.build.contract.AdapterContract;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;

/** Exercises GitHub's adapter as an installed executable, including its token boundaries. */
class GitHubContractTest extends AdapterContract {

    GitHubContractTest() {
        super(GitHubReader.class, "github", Path.of("src/test/resources/recordings"), "Bearer");
    }

    /** Reading, opening, a reply, a new thread and resolving; neither approving nor merging. */
    @Override
    protected AdapterDescription declared() {
        return AdapterDescription.of(
                "github",
                List.of("https://<host>/", "ssh://git@<host>/"),
                AdapterDescription.Service.of(
                        ForgeContracts.REVIEW,
                        List.of("token"),
                        "read",
                        "open",
                        "comment",
                        "thread-open",
                        "thread-resolve",
                        "account",
                        "sign-in"),
                AdapterDescription.Service.of(
                        ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"));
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
                    JavaExecutable.write(scratch, GitHubReader.class), declared(), scratch);
        } finally {
            try (Stream<Path> paths = Files.walk(scratch)) {
                for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }
}
