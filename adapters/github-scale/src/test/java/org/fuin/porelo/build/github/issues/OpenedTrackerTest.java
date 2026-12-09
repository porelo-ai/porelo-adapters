package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.fuin.porelo.build.github.tracker.GitHubIssueTracker;
import org.fuin.porelo.issues.api.IssueTracker;
import org.fuin.porelo.issues.api.model.BoardRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The tracker a caller opens in its own process, on the fake GitHub over HTTP. */
class OpenedTrackerTest {

    @Test
    void anOpenedTrackerKeepsItsCopyInTheFolderGivenAndAsksTheTokenAtEachCall(
            @TempDir(factory = OnDisk.class) final Path files) throws IOException {
        // Harm: a copy kept outside the caller's folder is lost to its restart or mixed with
        // another process's; a token read once is lent stale after the caller renewed it.
        try (ScaleRig rig = new ScaleRig("anOpenedTrackerKeepsItsCopyInTheFolderGiven", files)) {
            final Path folder = Files.createDirectories(files.resolve("opened"));
            final AtomicInteger asked = new AtomicInteger();
            final IssueTracker tracker =
                    GitHubIssueTracker.open(
                            rig.github.base(),
                            URI.create(ScaleRig.WEB),
                            HttpClient.newBuilder()
                                    .followRedirects(HttpClient.Redirect.NEVER)
                                    .build(),
                            folder,
                            () -> {
                                asked.incrementAndGet();
                                return ScaleRig.ACCESS.token();
                            },
                            new BoardRef(ScaleRig.BOARD));
            final BoardContent board = rig.prepare(() -> tracker.read(new View.WholeBoard()));
            rig.prepare(() -> tracker.read(new View.ChangedSince(board.token())));
            assertThat(board.issues())
                    .as("the opened tracker read the board over HTTP")
                    .isNotEmpty();
            final long kept;
            try (Stream<Path> walk = Files.walk(folder.resolve("boards"))) {
                kept = walk.filter(Files::isRegularFile).count();
            }
            assertThat(kept).as("board copies kept under the folder given").isPositive();
            assertThat(asked.get())
                    .as("the token asked once for each of the two reads")
                    .isEqualTo(2);
        }
    }
}
