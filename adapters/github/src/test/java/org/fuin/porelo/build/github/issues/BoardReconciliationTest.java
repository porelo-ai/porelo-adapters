package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.item;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ref;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A finished copy of a board compared with the board's item stamps, and read again where it
 * differs.
 */
class BoardReconciliationTest {

    private static final Instant NOW = Instant.parse("2026-11-30T09:00:00Z");

    private static final Duration LATER = Duration.ofMinutes(4);

    /** A clock the test moves on. */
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

        void pass(final Duration time) {
            now.updateAndGet(then -> then.plus(time));
        }
    }

    private final Scene scene = new Scene().withBoard();

    private final MovingClock clock = new MovingClock();

    private final Pace pace =
            new Pace(clock, org.fuin.porelo.wire.LimitFactors.DEFAULT, wait -> clock.pass(wait));

    private final Map<Integer, Built> built = new LinkedHashMap<>();

    @TempDir Path files;

    private BoardReads board;

    private BoardReads startAdapter() {
        return new BoardReads(
                pace, new BoardChanges(pace), new BoardCopies(pace, new BoardCopyFiles(files)));
    }

    @BeforeEach
    void start() {
        board = startAdapter();
    }

    /** Puts the issues on the board, each in the repository the function names. */
    private void fill(final int count) {
        for (int number = 1; number <= count; number++) {
            built.put(number, new Built("I_" + number, number));
        }
        publish();
    }

    /** Makes the fake show the issues as built now, as GitHub shows what a person changed. */
    private void publish() {
        final List<org.fuin.porelo.forge.github.GitHubGraphQl.ProjectItem> listed =
                new ArrayList<>();
        built.values().forEach(one -> listed.add(item(one.issue(), List.of())));
        scene.projects.items.put(ORG + "/1", listed);
    }

    private Map<String, TrackerIssue> read(final BoardReads reads) {
        final Map<String, TrackerIssue> all = new LinkedHashMap<>();
        IssuePage page = reads.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);
        page.issues().forEach(issue -> all.put(issue.reference(), issue));
        while (page.cursor() != null) {
            page = reads.page(scene.call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
            page.issues().forEach(issue -> all.put(issue.reference(), issue));
        }
        return all;
    }

    private Map<String, TrackerIssue> read() {
        return read(board);
    }

    /** Lets the time pass in steps that each use the copy, as a planner reading often does. */
    private Map<String, TrackerIssue> readAfter(final Duration total) {
        Map<String, TrackerIssue> last = read();
        for (Duration spent = Duration.ZERO;
                spent.compareTo(total) < 0;
                spent = spent.plus(LATER)) {
            clock.pass(LATER);
            last = read();
        }
        return last;
    }

    private static String reference(final int number) {
        return REPOSITORY + "#" + number;
    }

    @Test
    void aSubIssueLinkedOnGitHubWithoutAnyTimeMovingIsInTheNextWholeReadAfterTheInterval() {
        // Harm: a link made on GitHub staying unseen for good, as no time of the board shows it.
        fill(30);
        read();
        built.get(5).children = List.of(ref("I_7", 7));
        publish();

        final Map<String, TrackerIssue> early =
                readAfter(BoardCopies.RECONCILE_EVERY.minus(LATER.multipliedBy(3)));
        final Map<String, TrackerIssue> due = readAfter(LATER.multipliedBy(4));

        assertThat(early.get(reference(5)).children())
                .as("within the interval the copy answers as it was")
                .isEmpty();
        assertThat(due.get(reference(5)).children())
                .as("past the interval the link is in the read")
                .containsExactly(reference(7));
        assertThat(scene.projects.reads("issueBoard").stream().map(read -> read.arguments().get(0)))
                .as("both ends of the link are read again in one request")
                .containsExactly(List.of("I_5", "I_7"));
    }

    /** What one read asked with a token answered, all its pages together. */
    private record Answer(
            Map<String, TrackerIssue> issues, boolean unchanged, @Nullable String token) {}

    private Answer read(final @Nullable String since) {
        final Map<String, TrackerIssue> all = new LinkedHashMap<>();
        IssuePage page = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, since);
        page.issues().forEach(issue -> all.put(issue.reference(), issue));
        while (page.cursor() != null) {
            page = board.page(scene.call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
            page.issues().forEach(issue -> all.put(issue.reference(), issue));
        }
        return new Answer(all, page.unchanged(), page.changes());
    }

    @Test
    void aReaderThatAlwaysAsksWithItsTokenIsToldOfALinkMadeWithoutAnyTimeMoving() {
        // Harm: a planner that polls with its token never learning of a link no time shows.
        fill(30);
        @Nullable String token = read((String) null).token();
        built.get(5).children = List.of(ref("I_7", 7));
        publish();

        @Nullable TrackerIssue told = null;
        for (long poll = 0;
                poll < BoardCopies.RECONCILE_EVERY.dividedBy(LATER) + 2 && told == null;
                poll++) {
            clock.pass(LATER);
            final Answer answer = read(token);
            token = answer.token();
            final @Nullable TrackerIssue five = answer.issues().get(reference(5));
            if (five != null && !five.children().isEmpty()) {
                told = five;
            }
        }

        assertThat(told)
                .as("within the interval and one poll after it the link is answered")
                .isNotNull();
        assertThat(told.children()).as("the link itself").containsExactly(reference(7));
    }

    @Test
    void aReadPagingThroughACopyLosesNothingWhenAnotherReadChecksTheCopyMeanwhile() {
        // Harm: issues skipped or answered twice by a read whose copy changed under its pages.
        fill(150);
        readAfter(BoardCopies.RECONCILE_EVERY.minus(LATER));
        final IssuePage first = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);
        final Map<String, TrackerIssue> paged = new LinkedHashMap<>();
        first.issues().forEach(issue -> paged.put(issue.reference(), issue));
        built.remove(1);
        built.remove(2);
        publish();
        clock.pass(LATER);

        assertThat(read())
                .as("the read begun after the check answers the board as it is now")
                .hasSize(148);
        IssuePage page = first;
        int answered = first.issues().size();
        while (page.cursor() != null) {
            page = board.page(scene.call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
            answered += page.issues().size();
            page.issues().forEach(issue -> paged.put(issue.reference(), issue));
        }

        assertThat(paged)
                .as("the read that began before the check answers the board as it began, each once")
                .hasSize(150)
                .containsKey(reference(150));
        assertThat(answered).as("no issue answered twice").isEqualTo(150);
    }

    @Test
    void anItemRemovedFromTheBoardLeavesTheCopyAtTheNextCheck() {
        // Harm: an issue taken off the board still answered by the copy for as long as it lives.
        fill(30);
        read();
        built.remove(3);
        publish();

        final Map<String, TrackerIssue> due = readAfter(BoardCopies.RECONCILE_EVERY.plus(LATER));

        assertThat(due)
                .as("the issue is gone and the others stay")
                .hasSize(29)
                .doesNotContainKey(reference(3))
                .containsKey(reference(4));
    }

    @Test
    void aChangeAfterACheckIsAnsweredAsADeltaWithoutAWalk() {
        // Harm: every hourly check costing a walk of the whole board at the next change.
        fill(30);
        built.values().forEach(one -> one.updatedAt = NOW.minus(Duration.ofDays(3)));
        publish();
        read();
        clock.pass(BoardCopies.RECONCILE_EVERY.plus(LATER));
        IssuePage page = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, null);
        while (page.cursor() != null) {
            page = board.page(scene.call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
        }
        final String token = page.changes();
        final Built edited = built.get(10);
        edited.title = "Edited on GitHub";
        edited.updatedAt = clock.instant();
        publish();
        clock.pass(LATER);
        scene.withBoardChangedAt(edited.updatedAt);
        scene.projects.reads.clear();

        final IssuePage delta = board.page(scene.call, BOARD, BoardSide.BOARD, null, null, token);

        assertThat(delta.delta()).as("answered as a delta").isTrue();
        assertThat(delta.issues())
                .as("the issue as edited, alone")
                .singleElement()
                .satisfies(
                        issue -> {
                            assertThat(issue.reference()).isEqualTo(reference(10));
                            assertThat(issue.title()).isEqualTo("Edited on GitHub");
                        });
        assertThat(scene.projects.reads("projectItems"))
                .as("no item page of GitHub's GraphQL, no walk of the board")
                .isEmpty();
    }

    @Test
    void anItemEditedIsReadAgainAndOnlyIt() {
        // Harm: a whole board read again for one edited issue, or the edit not seen.
        fill(250);
        read();
        final Built edited = built.get(10);
        edited.title = "Edited on GitHub";
        edited.updatedAt = NOW.plusSeconds(60);
        publish();
        // The copy from its file keeps its last check's time, so the check falls due as it would
        // have in memory.
        clock.pass(BoardCopies.RECONCILE_EVERY.plusMinutes(1));
        scene.projects.reads.clear();

        final Map<String, TrackerIssue> due = read();

        assertThat(due.get(reference(10)).title())
                .as("the edit is read")
                .isEqualTo("Edited on GitHub");
        assertThat(scene.projects.reads("issueBoard").stream().map(read -> read.arguments().get(0)))
                .as("one request by id, for that issue alone")
                .containsExactly(List.of("I_10"));
    }

    @Test
    void anUnchangedBoardCostsOnlyItsStampPages() {
        // Harm: a check that reads every item again, as costly as the walk it is to save.
        fill(250);
        read();
        // The copy from its file keeps its last check's time, so the check falls due as it would
        // have in memory.
        clock.pass(BoardCopies.RECONCILE_EVERY.plusMinutes(1));
        scene.projects.reads.clear();

        final Map<String, TrackerIssue> due = read();

        assertThat(due).as("every issue answered").hasSize(250);
        assertThat(scene.projects.reads("projectItemStamps"))
                .as("three stamp pages of a hundred")
                .hasSize(3);
        assertThat(scene.projects.reads("projectItems")).as("no full item page").isEmpty();
        assertThat(scene.projects.reads("issueBoard")).as("no issue read by id").isEmpty();
    }

    @Test
    void aCopyTakenFromItsFileIsReconciledBeforeItAnswersOnceItsCheckIsDue() {
        // Harm: a restarted adapter answering a change no time shows, made while it was down, as
        // if none was, past the interval its last check allows.
        fill(40);
        read();
        built.get(8).children = List.of(ref("I_9", 9));
        publish();
        clock.pass(BoardCopies.RECONCILE_EVERY.plusMinutes(1));
        scene.projects.reads.clear();

        final Map<String, TrackerIssue> restarted = read(startAdapter());

        assertThat(scene.projects.reads("projectItems"))
                .as("the board is taken from the file, not walked")
                .isEmpty();
        assertThat(restarted.get(reference(8)).children())
                .as("the link made meanwhile is in the first answer")
                .containsExactly(reference(9));
    }

    @Test
    void aFailedReconciliationDropsTheCopyAndTheBoardIsWalkedAnew() {
        // Harm: a copy that could not be checked still answering, or the read failing for it.
        fill(40);
        read();
        built.get(8).children = List.of(ref("I_9", 9));
        publish();
        // The copy from its file keeps its last check's time, so the check falls due as it would
        // have in memory.
        clock.pass(BoardCopies.RECONCILE_EVERY.plusMinutes(1));
        scene.projects.reads.clear();
        scene.projects.failingOnce.put(
                "projectItemStamps",
                GitHubException.of(FailureKind.UNAVAILABLE, "GitHub is down", null));

        final Map<String, TrackerIssue> due = read();

        assertThat(scene.projects.reads("projectItems"))
                .as("the board was walked anew")
                .isNotEmpty();
        assertThat(due.get(reference(8)).children())
                .as("the walk shows the link")
                .containsExactly(reference(9));
    }

    @Test
    void aRateLimitFailsTheReadAndKeepsTheCopy() {
        // Harm: a rate limit dropping a good copy, so the next read walks the whole board again.
        fill(40);
        read();
        // The copy from its file keeps its last check's time, so the check falls due as it would
        // have in memory.
        clock.pass(BoardCopies.RECONCILE_EVERY.plusMinutes(1));
        scene.projects.failingOnce.put(
                "projectItemStamps",
                GitHubException.of(FailureKind.RATE_LIMITED, "API rate limit exceeded", null));

        assertThatThrownBy(this::read)
                .as("the read fails as a rate limit")
                .isInstanceOfSatisfying(
                        ForgeIssuesRefused.class,
                        refused ->
                                assertThat(refused.reason())
                                        .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED));
        // The pace holds every request for the wait GitHub named.
        clock.pass(Duration.ofMinutes(2));
        scene.projects.reads.clear();
        final Map<String, TrackerIssue> again = read();

        assertThat(again).as("the copy answers").hasSize(40);
        assertThat(scene.projects.reads("projectItemStamps"))
                .as("the check ran again")
                .isNotEmpty();
        assertThat(scene.projects.reads("projectItems"))
                .as("the board was not walked anew")
                .isEmpty();
    }

    @Test
    void aBoardOfSeveralRepositoriesIsCheckedByItsRepositoriesAndLosesNothing() {
        // Harm: stamps of one repository missed, so its issues leave the copy.
        for (int number = 1; number <= 300; number++) {
            final Built one = new Built("I_" + number, number);
            one.repository = ORG + (number % 3 == 0 ? "/lib" : "/app");
            built.put(number, one);
        }
        publish();
        read();
        built.get(7).title = "Edited on GitHub";
        built.get(7).updatedAt = NOW.plusSeconds(60);
        publish();
        // The copy from its file keeps its last check's time, so the check falls due as it would
        // have in memory.
        clock.pass(BoardCopies.RECONCILE_EVERY.plusMinutes(1));
        scene.projects.reads.clear();

        final Map<String, TrackerIssue> due = read();

        assertThat(due).as("every issue still in the copy").hasSize(300);
        assertThat(due.get(REPOSITORY + "#7").title())
                .as("the edit is read")
                .isEqualTo("Edited on GitHub");
        assertThat(
                        scene.projects.reads("projectItemStamps").stream()
                                .map(read -> read.arguments().get(4))
                                .distinct())
                .as("asked by repository")
                .contains("repo:" + ORG + "/app", "repo:" + ORG + "/lib");
    }
}
