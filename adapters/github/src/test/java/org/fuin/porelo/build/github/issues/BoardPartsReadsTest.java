package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.item;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A board's copy walked by its repositories side by side, as against walked page by page. */
class BoardPartsReadsTest {

    private static final Instant NOW = Instant.parse("2026-11-30T09:00:00Z");

    private static final List<String> REPOSITORIES =
            List.of(ORG + "/app", ORG + "/lib", ORG + "/docs");

    /** A clock the pace's waits move, safe to read from the workers. */
    private static final class MovingClock extends Clock {

        private final AtomicReference<Instant> now = new AtomicReference<>(NOW);

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }

        void pass(final Duration wait) {
            now.updateAndGet(then -> then.plus(wait));
        }
    }

    private final Scene scene = new Scene().withBoard();

    private final MovingClock clock = new MovingClock();

    private final List<Duration> waits = Collections.synchronizedList(new ArrayList<>());

    private final Pace pace =
            new Pace(
                    clock,
                    org.fuin.porelo.wire.LimitFactors.DEFAULT,
                    wait -> {
                        waits.add(wait);
                        clock.pass(wait);
                    });

    private final BoardCopies.ItemPages byQuery =
            (call, org, number, after, first, query) ->
                    scene.projects.projectItems(
                            call.token(), org, number, after, first, IssueLists.ITEM_LIMITS, query);

    /** The board's items, the repositories taking turns, as one board of many may be filled. */
    private static List<GitHubGraphQl.ProjectItem> interleaved(final int count) {
        final List<GitHubGraphQl.ProjectItem> items = new ArrayList<>();
        for (int number = 1; number <= count; number++) {
            final Built built = new Built("I_" + number, number);
            built.repository = REPOSITORIES.get(number % REPOSITORIES.size());
            items.add(item(built.issue(), List.of()));
        }
        return items;
    }

    /**
     * Reads every page of the board through the copies given, a call for each as the planner does.
     */
    private List<String> readWhole(final BoardCopies copies) {
        final BoardReads board = new BoardReads(pace, new BoardChanges(pace), copies);
        final List<String> references = new ArrayList<>();
        IssuePage page = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);
        page.issues().forEach(issue -> references.add(issue.reference()));
        while (page.cursor() != null) {
            page = board.page(scene.call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
            page.issues().forEach(issue -> references.add(issue.reference()));
        }
        return references;
    }

    /** Where the copies' files go, never the account's own cache. */
    @TempDir Path files;

    private BoardCopies byParts() {
        return new BoardCopies(pace, new BoardCopyFiles(files.resolve("parts")), byQuery, true);
    }

    private static List<String> inRepository(
            final List<String> references, final String repository) {
        return references.stream()
                .filter(reference -> reference.startsWith(repository + "#"))
                .toList();
    }

    private List<String> queriesAsked() {
        return scene.projects.reads("projectItems").stream()
                .filter(read -> read.arguments().size() > 4)
                .map(read -> (String) read.arguments().get(4))
                .toList();
    }

    @Test
    void aBoardWhoseFirstPageHoldsOneRepositoryIsWalkedByTheRepositoriesAnUnlistedReadNames() {
        // Harm: a board ordered by repository, as a planner's is, walked page by page for minutes
        // because its first page names only one repository.
        final List<GitHubGraphQl.ProjectItem> grouped = new ArrayList<>();
        int number = 0;
        for (final String repository : REPOSITORIES) {
            for (int one = 0; one < 150; one++) {
                number++;
                final Built built = new Built("I_" + number, number);
                built.repository = repository;
                grouped.add(item(built.issue(), List.of()));
            }
        }
        scene.projects.items.put(ORG + "/1", grouped);
        final BoardReads board = new BoardReads(pace, new BoardChanges(pace), byParts());

        final java.util.Set<String> members =
                board.boardMembers(
                        scene.call,
                        BOARD,
                        REPOSITORIES.stream().map(name -> IssueFixtures.WEB + name).toList());

        assertThat(queriesAsked())
                .as("each repository the read names is walked as a part")
                .contains("repo:" + ORG + "/lib", "repo:" + ORG + "/docs");
        assertThat(members).as("every issue on the board, once").hasSize(450);
    }

    @Test
    void aWalkByPartsAnswersTheIssuesOfTheSerialWalkOnceEach() {
        // Harm: an issue lost or answered twice because its repository's part was walked apart.
        scene.projects.items.put(ORG + "/1", interleaved(450));
        final List<String> serial =
                readWhole(
                        new BoardCopies(
                                pace, new BoardCopyFiles(files.resolve("serial")), byQuery, false));
        scene.projects.reads.clear();

        final List<String> parts = readWhole(byParts());

        assertThat(queriesAsked()).as("the parts were asked").isNotEmpty();
        assertThat(parts).as("no issue twice").doesNotHaveDuplicates();
        assertThat(parts)
                .as("the same issues as the serial walk")
                .containsExactlyInAnyOrderElementsOf(serial);
        assertThat(parts.subList(0, 100))
                .as("the first page, whose order the board gave, is the serial walk's")
                .isEqualTo(serial.subList(0, 100));
        for (final String repository : REPOSITORIES) {
            assertThat(inRepository(parts, repository))
                    .as("the order within " + repository + " is the board's")
                    .isEqualTo(inRepository(serial, repository));
        }
    }

    @Test
    void theRequestsOfAWalkByPartsAreTheFirstPageAndTheSumOfTheParts() {
        // Harm: a part walked twice, or a request not counted, so the log of the read lies.
        scene.projects.items.put(ORG + "/1", interleaved(450));

        readWhole(byParts());

        final int pagesOfParts = 3 * 2;
        assertThat(scene.projects.reads("projectItems"))
                .as("the first page and each part's two pages of 100")
                .hasSize(1 + pagesOfParts);
        assertThat(scene.call.meter().requests())
                .as("every request counted, the workers' and the item list's among them")
                .isEqualTo(
                        scene.projects.reads.size()
                                + scene.rest.calls("projectItemsIfChanged").size());
    }

    @Test
    void aSecondaryLimitFailsTheWalkWithGitHubsWaitAndTheWalkAfterItLosesNothing() {
        // Harm: a second gate beside the pace that sleeps out GitHub's wait inside the call, or a
        // part lost with its page.
        scene.projects.items.put(ORG + "/1", interleaved(450));
        final List<String> serial =
                readWhole(
                        new BoardCopies(
                                pace, new BoardCopyFiles(files.resolve("serial")), byQuery, false));
        scene.projects.reads.clear();
        final Duration named = Duration.ofSeconds(45);
        scene.projects.partRefusedOnce =
                GitHubException.of(
                        FailureKind.RATE_LIMITED,
                        "You have exceeded a secondary rate limit",
                        named);

        assertThatThrownBy(() -> readWhole(byParts()))
                .as("the walk fails with GitHub's wait")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused -> {
                            assertThat(refused.reason())
                                    .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
                            assertThat(refused.retryAfterSeconds()).isEqualTo(45);
                        });
        assertThat(waits).as("nothing waited for inside the call").isEmpty();
        clock.pass(named);
        final List<String> parts = readWhole(byParts());

        assertThat(parts).as("every issue in the end").containsExactlyInAnyOrderElementsOf(serial);
    }

    @Test
    void aPageGitHubFindsTooCostlyIsHalvedInEachPartOnItsOwn() {
        // Harm: one part's costly page halving the others', or a part never ending.
        scene.projects.items.put(ORG + "/1", interleaved(450));
        scene.projects.mostItemsPerPage = 30;

        final List<String> parts = readWhole(byParts());

        assertThat(parts).as("every issue read").hasSize(450);
        for (final String repository : REPOSITORIES) {
            assertThat(
                            scene.projects.reads("projectItems").stream()
                                    .filter(
                                            read ->
                                                    read.arguments().size() > 4
                                                            && ("repo:" + repository)
                                                                    .equals(
                                                                            read.arguments()
                                                                                    .get(4)))
                                    .map(read -> read.arguments().get(3))
                                    .limit(3))
                    .as("each part halved from the full page until GitHub answered: " + repository)
                    .containsExactly(100, 50, 25);
        }
    }

    @Test
    void aRepositoryTheFirstPageDoesNotNameIsNotLostAndTheOrderStaysTheBoards() {
        // Harm: issues of a repository that only later pages hold missing from the copy.
        final List<GitHubGraphQl.ProjectItem> items = new ArrayList<>();
        for (int number = 1; number <= 300; number++) {
            final Built built = new Built("I_" + number, number);
            built.repository =
                    number <= 60
                            ? REPOSITORIES.get(0)
                            : number <= 150 ? REPOSITORIES.get(1) : REPOSITORIES.get(2);
            items.add(item(built.issue(), List.of()));
        }
        scene.projects.items.put(ORG + "/1", items);
        final List<String> serial =
                readWhole(
                        new BoardCopies(
                                pace, new BoardCopyFiles(files.resolve("serial")), byQuery, false));

        final List<String> parts = readWhole(byParts());

        assertThat(parts).as("every issue, in the board's order").isEqualTo(serial).hasSize(300);
    }

    @Test
    void withoutTheFlagTheBoardIsWalkedPageByPageAndNoPartIsAsked() {
        // Harm: parts asked of a client that cannot ask for them yet.
        scene.projects.items.put(ORG + "/1", interleaved(450));

        final List<String> serial =
                readWhole(
                        new BoardCopies(
                                pace, new BoardCopyFiles(files.resolve("serial")), byQuery, false));

        assertThat(serial).as("every issue").hasSize(450);
        assertThat(queriesAsked()).as("no part asked").isEmpty();
    }
}
