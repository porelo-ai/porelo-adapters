package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.TOKEN;
import static org.fuin.porelo.build.github.issues.IssueFixtures.WEB;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.forge.github.Exchange;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.IssuePage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Each board read logs what it asked of GitHub, so the requests and GraphQL points a whole read
 * costs the operator's token are seen, and the line never carries the token lent.
 */
class BoardReadLogTest {

    private final Scene scene = new Scene().withBoard();

    private final List<String> lines = new ArrayList<>();

    private GitHubIssues issues;

    @TempDir Path files;

    @BeforeEach
    void start() {
        issues =
                new GitHubIssues(
                        new IssueCall.Maker(
                                web -> scene.rest,
                                web -> scene.projects,
                                Duration.ofMinutes(1),
                                Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC)),
                        new Pace(),
                        new BoardChanges(new Pace()),
                        lines::add,
                        new BoardCopyFiles(files));
    }

    @Test
    void aBoardPageLogsItsRequestsAndPointsAsGitHubAnsweredThem() {
        scene.projects.items.put(ORG + "/1", IssueFixtures.items(3));

        final IssuePage page =
                issues.board(new ForgeAccess(WEB, TOKEN), BOARD, BoardSide.BOARD, null, null, null);

        final int asked = scene.projects.calls.size() + scene.rest.calls.size();
        assertThat(page.issues()).as("the board's three issues").hasSize(3);
        assertThat(asked).as("the read asked GitHub").isPositive();
        assertThat(lines).as("one line for the one call").hasSize(1);
        assertThat(lines.get(0))
                .as("the line counts every request the fakes answered, each costing one point")
                .contains("3 issues")
                .contains(asked + " requests")
                .contains("0 not modified")
                .contains("bytes")
                .contains(scene.projects.calls.size() + " GraphQL points");
        assertThat(lines.get(0)).as("the token lent never in a log line").doesNotContain(TOKEN);
    }

    @Test
    void theBytesOfEveryAnswerReadDuringACallAreCountedForItAloneAndNeverThrow() {
        // Harm: the bytes a read takes from GitHub unseen, or counted for another call.
        final CallMeter meter = new CallMeter();
        final CallMeter other = new CallMeter();

        CallMeter.heard(new Exchange("GET", "/before", 200, 999, Duration.ZERO));
        meter.during(
                () -> {
                    CallMeter.heard(new Exchange("POST", "/graphql", 200, 1200, Duration.ZERO));
                    other.during(
                            () -> {
                                CallMeter.heard(new Exchange("GET", "/x", 304, 7, Duration.ZERO));
                                return null;
                            });
                    CallMeter.heard(new Exchange("GET", "/issues", 304, 0, Duration.ZERO));
                    return null;
                });
        CallMeter.heard(new Exchange("GET", "/after", 200, 999, Duration.ZERO));

        assertThat(meter.bytes()).as("the call's own answers only").isEqualTo(1200);
        assertThat(other.bytes()).as("the inner call's own").isEqualTo(7);
    }

    @Test
    void aFailedBoardReadStillLogsWhatItAsked() {
        final String missing = WEB + "orgs/" + ORG + "/projects/9";

        assertThatThrownBy(
                        () ->
                                issues.board(
                                        new ForgeAccess(WEB, TOKEN),
                                        missing,
                                        BoardSide.BOARD,
                                        null,
                                        null,
                                        null))
                .as("a project GitHub does not show is refused");

        assertThat(lines).as("the refused call logged too").hasSize(1);
        assertThat(lines.get(0))
                .as("the line says it was refused and what it asked")
                .contains("refused")
                .contains("requests")
                .doesNotContain(TOKEN);
    }
}
