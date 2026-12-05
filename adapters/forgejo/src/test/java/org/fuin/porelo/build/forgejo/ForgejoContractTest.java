package org.fuin.porelo.build.forgejo;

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

/** Exercises Forgejo's adapter as an installed executable through its build and review services. */
class ForgejoContractTest extends AdapterContract {
    ForgejoContractTest() {
        super(ForgejoReader.class, "forgejo", Path.of("src/test/resources/recordings"), "token");
    }

    /** Reading, opening and a new thread; neither a reply nor resolving, approving or merging. */
    @Override
    protected AdapterDescription declared() {
        return AdapterDescription.of(
                "forgejo",
                List.of("https://<host>/"),
                AdapterDescription.Service.of(
                        ForgeContracts.REVIEW,
                        List.of("token"),
                        "read",
                        "open",
                        "thread-open",
                        "account",
                        "sign-in"),
                AdapterDescription.Service.of(
                        ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"));
    }

    /** Forgejo's API lies at {@code /api/v1} on its origin. */
    @Override
    protected String reviewApiPath() {
        return "/api/v1";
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
