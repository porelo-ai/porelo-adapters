package org.fuin.porelo.build.github.issues;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;

/**
 * A test build's fault: when a write is answered while the file {@code limit-now} lies in the
 * adapter's cache folder, the next read of GitHub's takes the file away and answers GitHub's rate
 * limit with a wait of 30 seconds, which the adapter's pace then holds every request of the token
 * for. So a save's read back meets the limit, and the token's real limit is not spent.
 */
public final class MarkerFault implements ReadFault {

    private static final Duration WAIT = Duration.ofSeconds(30);

    private final Path marker = cache().resolve("porelo/adapters/github/limit-now");

    private volatile boolean armed;

    /** Constructor, for the service loader. */
    public MarkerFault() {}

    private static Path cache() {
        final String xdg = System.getenv("XDG_CACHE_HOME");
        if (xdg != null && !xdg.isBlank()) {
            return Path.of(xdg);
        }
        return Path.of(System.getProperty("user.home"), ".cache");
    }

    @Override
    public void written() {
        if (Files.exists(marker)) {
            armed = true;
        }
    }

    @Override
    public void whole(final String reason) {
        // A test build's record of why a read with a token was answered whole, beside the marker.
        try {
            Files.createDirectories(marker.getParent());
            Files.writeString(
                    marker.resolveSibling("whole.log"),
                    java.time.Instant.now() + " " + reason + "\n",
                    java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public void before() {
        if (!armed) {
            return;
        }
        armed = false;
        try {
            Files.deleteIfExists(marker);
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
        throw GitHubException.of(
                FailureKind.RATE_LIMITED, "API rate limit exceeded (the test build's fault)", WAIT);
    }
}
