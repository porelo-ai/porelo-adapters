package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.END;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.TOKEN;
import static org.fuin.porelo.build.github.issues.IssueFixtures.WEB;
import static org.fuin.porelo.build.github.issues.IssueFixtures.item;
import static org.fuin.porelo.build.github.issues.IssueFixtures.items;
import static org.fuin.porelo.build.github.issues.IssueFixtures.onBoard;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The adapter's copy of a board as its one durable truth: kept in its file after every change it
 * takes on, the base of the next delta after a restart, laid on by the adapter's writes, and the
 * source of every whole answer once it exists.
 */
class BoardCopyKeptTest {

    private final Scene scene = new Scene().withBoard();

    /** A clock a test moves on, so a copy's check falls due without waiting. */
    private final AtomicReference<Instant> now =
            new AtomicReference<>(Instant.now().truncatedTo(ChronoUnit.SECONDS));

    private final Clock clock =
            new Clock() {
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
            };

    private final Pace pace = new Pace(clock, LimitFactors.DEFAULT, wait -> {});

    @TempDir Path dir;

    /** A call whose deadline lies past every time a test moves its clock to. */
    private final IssueCall call =
            new IssueCall(
                    WEB, TOKEN, scene.rest, scene.projects, Instant.now().plus(Duration.ofDays(2)));

    private final Instant changedAt = now.get();

    /** One adapter process: its tokens, its copies and its reads, on the files of the test. */
    private final class Adapter {
        final BoardChanges changes = new BoardChanges(pace);
        final BoardCopies copies = new BoardCopies(pace, new BoardCopyFiles(dir));
        final BoardReads reads = new BoardReads(pace, changes, copies);

        List<IssuePage> read(final String since) {
            final List<IssuePage> pages = new ArrayList<>();
            IssuePage page = reads.page(call, BOARD, BoardSide.BOARD, null, null, since);
            pages.add(page);
            while (page.cursor() != null) {
                page = reads.page(call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
                pages.add(page);
            }
            return pages;
        }

        String holder() {
            return changes.holder(call.token());
        }
    }

    private static List<String> references(final List<IssuePage> pages) {
        return pages.stream()
                .flatMap(page -> page.issues().stream())
                .map(TrackerIssue::reference)
                .toList();
    }

    private static TrackerIssue issue(final List<IssuePage> pages, final String reference) {
        return pages.stream()
                .flatMap(page -> page.issues().stream())
                .filter(one -> one.reference().equals(reference))
                .findFirst()
                .orElseThrow();
    }

    private static List<GitHubGraphQl.ItemValue> done(final Instant at) {
        return List.of(new GitHubGraphQl.ItemValue("F_status", "O_done", "Done", null, null, at));
    }

    /** The board as GitHub shows it after one issue's Status became Done at a time. */
    private void movedOnGitHub(final int count, final int number, final Instant at) {
        final List<GitHubGraphQl.ProjectItem> board =
                new ArrayList<>(scene.projects.items.get(ORG + "/1"));
        board.set(number - 1, item(new Built("I_" + number, number).issue(), done(at)));
        scene.projects.items.put(ORG + "/1", board);
        scene.withBoardChangedAt(at);
    }

    /** The item page reads that walked the board: unfiltered, a whole page at a time. */
    private List<FakeGitHubProjects.Read> walkedPages(final int from) {
        final List<FakeGitHubProjects.Read> all = scene.projects.reads("projectItems");
        return all.subList(from, all.size()).stream()
                .filter(read -> read.arguments().size() == 4)
                .filter(read -> !Integer.valueOf(1).equals(read.arguments().get(3)))
                .toList();
    }

    /**
     * Writes Status Done on issue 1 through an adapter's copies, as GitHubIssues does: copies
     * readied, GitHub changed, the issue read back and laid.
     *
     * @param seenAfter The board's time the read back after the write sees.
     */
    private void writeOneDone(final Adapter adapter, final Instant seenAfter) {
        final BoardCopies.Write write = adapter.copies.beforeWrite(call, adapter.holder());
        final Built built = new Built("I_1", 1);
        scene.projects.byNumber.put(REPOSITORY + "#1", onBoard(built.issue(), done(changedAt)));
        movedOnGitHub(0, 1, changedAt);
        scene.withBoardChangedAt(seenAfter);
        adapter.changes.forget();
        adapter.copies.afterWrite(call, write, List.of(REPOSITORY + "#1"));
    }

    @Test
    void aDeltaIsKeptInTheFileSoARestartedAdapterPlacesTheTokenTheDeltaGave() {
        // Harm: a restart after any change on GitHub answers the board whole, as the file still
        // held the copy of the walk before it and no token of a later read placed in it.
        scene.projects.items.put(ORG + "/1", items(3));
        final Adapter first = new Adapter();
        final String walked = first.read(null).getLast().changes();
        // Each read at a time of its own, as a token places by the time of its read.
        now.set(now.get().plusSeconds(10));
        movedOnGitHub(3, 2, now.get());
        first.changes.forget();
        final String afterDelta = first.read(walked).getLast().changes();
        now.set(now.get().plusSeconds(10));

        final List<IssuePage> pages = new Adapter().read(afterDelta);

        assertThat(pages.get(0).delta())
                .as("the restarted adapter answers the delta's token as a delta, not whole")
                .isTrue();
    }

    @Test
    void aWriteLaidOnTheCopyIsTheNextDeltaAfterARestartWithoutAnItemRead() {
        // Harm: a restart after the planner's own save walks the whole board, as the file of the
        // copy the write was laid on could not be taken.
        scene.projects.items.put(ORG + "/1", items(40));
        final Adapter first = new Adapter();
        final String token = first.read(null).getLast().changes();
        writeOneDone(first, changedAt);
        final int itemReads = scene.projects.reads("projectItems").size();

        final List<IssuePage> pages = new Adapter().read(token);

        assertThat(pages.get(0).delta()).as("answered as a delta").isTrue();
        assertThat(references(pages)).as("the issue written").containsExactly(REPOSITORY + "#1");
        assertThat(issue(pages, REPOSITORY + "#1").fields())
                .as("as written")
                .containsEntry("Status", "Done");
        assertThat(scene.projects.reads("projectItems"))
                .as("no item page read: the write as laid is the delta")
                .hasSize(itemReads);
    }

    @Test
    void aChangeWhoseItemTimeLiesInAnEarlierDayThanTheReadIsADelta() {
        // Harm: a change GitHub dates before the day of the copy's read, which a filter by day
        // never lists, left off the planner's board.
        scene.projects.items.put(ORG + "/1", items(3));
        // The board was last changed days before the copy's read.
        scene.withBoardChangedAt(changedAt.minus(Duration.ofDays(3)));
        // The board settled before the copy's read.
        now.set(now.get().plus(BoardChanges.SETTLING).plusSeconds(10));
        final Adapter adapter = new Adapter();
        final String token = adapter.read(null).getLast().changes();
        now.set(now.get().plusSeconds(10));
        // GitHub tells the change only now, dated two days back.
        final Instant earlierDay = changedAt.minus(Duration.ofDays(2));
        final List<GitHubGraphQl.ProjectItem> board =
                new ArrayList<>(scene.projects.items.get(ORG + "/1"));
        board.set(1, item(new Built("I_2", 2).issue(), done(earlierDay)));
        scene.projects.items.put(ORG + "/1", board);
        scene.withBoardChangedAt(earlierDay);
        adapter.changes.forget();
        now.set(now.get().plusSeconds(10));

        final List<IssuePage> pages = adapter.read(token);

        assertThat(pages.get(0).delta()).as("answered as a delta").isTrue();
        assertThat(references(pages)).as("the issue changed").containsExactly(REPOSITORY + "#2");
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("its new status")
                .containsEntry("Status", "Done");
    }

    @Test
    void aChangeBetweenAnItemsWalkAndItsItemListPageIsToldAtTheNextDelta() {
        // Harm: a person's move made after the walk read the item and before the item list read
        // its page, held by the copy as before while the list's tag already covers it, so the
        // next delta finds the page unchanged and the move stays off the board for an hour.
        scene.projects.items.put(ORG + "/1", items(3));
        now.set(now.get().plus(BoardChanges.SETTLING).plusSeconds(10));
        final Instant moved = now.get();
        final AtomicBoolean once = new AtomicBoolean();
        // The list's page is read once the walk's page stands, a move made in between.
        final java.util.concurrent.CountDownLatch walked =
                new java.util.concurrent.CountDownLatch(1);
        scene.projects.afterItemPage = walked::countDown;
        scene.rest.itemList =
                board -> {
                    try {
                        walked.await(30, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    if (once.compareAndSet(false, true)) {
                        movedOnGitHub(3, 2, moved);
                    }
                    return scene.projects.summaries(board);
                };
        final Adapter adapter = new Adapter();
        final String token = adapter.read(null).getLast().changes();
        adapter.changes.forget();
        now.set(now.get().plusSeconds(10));

        final List<IssuePage> pages = adapter.read(token);

        assertThat(pages.get(0).delta()).as("answered as a delta").isTrue();
        assertThat(references(pages)).as("the issue moved").contains(REPOSITORY + "#2");
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("its move")
                .containsEntry("Status", "Done");
    }

    @Test
    void aChangeInTheSameSecondAsTheWalksReadOfItsItemIsToldAtTheNextDelta() {
        // Harm: a person's move made in the same second the walk read the item, after it, kept
        // under the list's new tag while the copy holds the item as before, so the next delta
        // finds the page unchanged and the move stays off the board for an hour.
        now.set(now.get().plus(BoardChanges.SETTLING).plusSeconds(10));
        final Instant moved = now.get();
        final Built second = new Built("I_2", 2);
        second.updatedAt = moved;
        final List<GitHubGraphQl.ProjectItem> board = new ArrayList<>(items(3));
        board.set(1, item(second.issue(), List.of()));
        scene.projects.items.put(ORG + "/1", board);
        final AtomicBoolean once = new AtomicBoolean();
        // The list's page is read once the walk's page stands, a move made in between.
        final java.util.concurrent.CountDownLatch walked =
                new java.util.concurrent.CountDownLatch(1);
        scene.projects.afterItemPage = walked::countDown;
        scene.rest.itemList =
                listed -> {
                    try {
                        walked.await(30, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    if (once.compareAndSet(false, true)) {
                        movedOnGitHub(3, 2, moved);
                    }
                    return scene.projects.summaries(listed);
                };
        final Adapter adapter = new Adapter();
        final String token = adapter.read(null).getLast().changes();
        adapter.changes.forget();
        now.set(now.get().plusSeconds(10));

        final List<IssuePage> pages = adapter.read(token);

        assertThat(references(pages)).as("the issue moved").contains(REPOSITORY + "#2");
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("its move")
                .containsEntry("Status", "Done");
    }

    @Test
    void aKeptPageGitHubRefusesIsWalkedFromTheFirstPageNotFailedAtEveryDelta() {
        // Harm: a cursor GitHub no longer takes, kept in the copy and its file, failing every
        // later poll of the board with an error.
        scene.projects.items.put(ORG + "/1", items(150));
        final Adapter adapter = new Adapter();
        final String token = adapter.read(null).getLast().changes();
        now.set(now.get().plusSeconds(10));
        movedOnGitHub(150, 2, now.get());
        adapter.changes.forget();
        scene.rest.failingOnce.put(
                "projectItemsIfChanged",
                GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null));

        final List<IssuePage> pages = adapter.read(token);

        assertThat(pages.get(0).delta()).as("answered as a delta").isTrue();
        assertThat(references(pages))
                .as("the issue moved, and no issue gone")
                .containsExactly(REPOSITORY + "#2");
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("its move")
                .containsEntry("Status", "Done");
    }

    @Test
    void anEmptyKeptPageWhereTheCopyHeldItemsIsWalkedFromTheFirstPageNotReadAsItemsGone() {
        // Harm: a kept cursor GitHub answers with an empty page read as a board emptied, so the
        // planner's board loses its cards or is answered whole for a removal that never was.
        scene.projects.items.put(ORG + "/1", items(50));
        final Adapter adapter = new Adapter();
        final String token = adapter.read(null).getLast().changes();
        now.set(now.get().plusSeconds(10));
        movedOnGitHub(50, 2, now.get());
        adapter.changes.forget();
        final java.util.concurrent.atomic.AtomicInteger asked =
                new java.util.concurrent.atomic.AtomicInteger();
        scene.rest.itemList =
                listed ->
                        asked.incrementAndGet() <= 1 ? List.of() : scene.projects.summaries(listed);

        final List<IssuePage> pages = adapter.read(token);

        assertThat(pages.get(0).delta()).as("answered as a delta").isTrue();
        assertThat(references(pages))
                .as("the issue moved, and no issue gone")
                .containsExactly(REPOSITORY + "#2");
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("its move")
                .containsEntry("Status", "Done");
    }

    @Test
    void aWalkWaitsOnTheItemListBesideItNoLongerThanItsCallMay() throws InterruptedException {
        // Harm: a board read held past its deadline, and every other read of the copy behind
        // it, while the item list read beside the walk waits out a rate limit.
        scene.projects.items.put(ORG + "/1", items(3));
        final java.util.concurrent.CountDownLatch release =
                new java.util.concurrent.CountDownLatch(1);
        scene.rest.itemList =
                listed -> {
                    try {
                        release.await(10, java.util.concurrent.TimeUnit.SECONDS);
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return scene.projects.summaries(listed);
                };
        final IssueCall shortCall =
                new IssueCall(WEB, TOKEN, scene.rest, scene.projects, now.get().plusSeconds(1));
        final Adapter adapter = new Adapter();
        try {
            final long started = System.nanoTime();

            final IssuePage page =
                    adapter.reads.page(shortCall, BOARD, BoardSide.BOARD, null, null, null);

            assertThat(Duration.ofNanos(System.nanoTime() - started))
                    .as("answered within the call's second and a grace, not after the list")
                    .isLessThan(Duration.ofSeconds(5));
            assertThat(page.issues()).as("the board answered").hasSize(3);
        } finally {
            release.countDown();
        }
    }

    @Test
    void aDeltaRacingAWriteKeepsTheWriteInTheCopyAndItsFile() {
        // Harm: a delta walked while the planner saved an issue replacing the copy the save was
        // laid on, so the file a restart takes holds the board without the save.
        scene.projects.items.put(ORG + "/1", items(3));
        now.set(now.get().plus(BoardChanges.SETTLING).plusSeconds(10));
        final Adapter adapter = new Adapter();
        final String token = adapter.read(null).getLast().changes();
        now.set(now.get().plusSeconds(10));
        movedOnGitHub(3, 2, now.get());
        adapter.changes.forget();
        final Instant saved = now.get().plusSeconds(5);
        final AtomicBoolean once = new AtomicBoolean();
        scene.rest.itemList =
                listed -> {
                    final List<org.fuin.porelo.forge.github.ProjectItemSummary> list =
                            scene.projects.summaries(listed);
                    if (once.compareAndSet(false, true)) {
                        writeOneDone(adapter, saved);
                    }
                    return list;
                };
        adapter.read(token);

        final BoardCopyFiles.Loaded file =
                java.util.Objects.requireNonNull(
                        new BoardCopyFiles(dir)
                                .loadAny(WEB, ORG, 1, TOKEN, Long.MAX_VALUE, why -> {}));
        assertThat(file.issues())
                .as("the file a restart takes holds the save")
                .filteredOn(one -> one.reference().equals(REPOSITORY + "#1"))
                .singleElement()
                .satisfies(
                        one ->
                                assertThat(one.fields())
                                        .as("as saved")
                                        .containsEntry("Status", "Done"));
    }

    @Test
    void noReadAsksGitHubsFilterForWhatChangedSinceADay() {
        // Harm: GitHub's filter takes a day, not a time, and misses a change dated before it.
        scene.projects.items.put(ORG + "/1", items(3));
        final Adapter first = new Adapter();
        final String walked = first.read(null).getLast().changes();
        now.set(now.get().plusSeconds(10));
        movedOnGitHub(3, 2, now.get());
        first.changes.forget();
        final String afterDelta = first.read(walked).getLast().changes();
        now.set(now.get().plusSeconds(10));
        movedOnGitHub(3, 3, now.get());
        now.set(now.get().plusSeconds(10));

        new Adapter().read(afterDelta);
        new Adapter().read(null);

        assertThat(scene.projects.reads("projectItems"))
                .as("no item read with a filter by time")
                .noneSatisfy(
                        read ->
                                assertThat(read.arguments())
                                        .anySatisfy(
                                                argument ->
                                                        assertThat(String.valueOf(argument))
                                                                .contains("updated:")));
    }

    @Test
    void aCheckThatFindsTheBoardAsHeldLeavesTheTokenPlacingInTheFileAfterARestart() {
        // Harm: after the hourly check rewrote the file with the check's time, a restart no longer
        // placed the token of the read before it and answered the next change whole.
        scene.projects.items.put(ORG + "/1", items(3));
        final Adapter first = new Adapter();
        final String token = first.read(null).getLast().changes();
        now.set(now.get().plus(BoardCopies.RECONCILE_EVERY).plusSeconds(60));
        assertThat(first.read(token).get(0).unchanged())
                .as("the check found the board as held")
                .isTrue();
        now.set(now.get().plusSeconds(10));
        movedOnGitHub(3, 2, now.get());
        now.set(now.get().plusSeconds(10));
        final int stamps = scene.projects.reads("projectItemStamps").size();

        final List<IssuePage> pages = new Adapter().read(token);

        assertThat(pages.get(0).delta()).as("the token placed: the change as a delta").isTrue();
        assertThat(references(pages)).as("the issue moved").containsExactly(REPOSITORY + "#2");
        assertThat(scene.projects.reads("projectItemStamps"))
                .as("no check of the stamps again after the restart")
                .hasSize(stamps);
    }

    @Test
    void aWriteLeavesTheFileForTheWriteToLayOn() throws IOException {
        // Harm: a write deleting the copy's file, so a restart before the write was laid walks.
        scene.projects.items.put(ORG + "/1", items(3));
        final Adapter adapter = new Adapter();
        adapter.read(null);

        adapter.copies.beforeWrite(call, adapter.holder());

        try (Stream<Path> files = Files.list(dir)) {
            assertThat(files.filter(file -> file.toString().endsWith(".board")))
                    .as("the board's file is still there")
                    .hasSize(1);
        }
    }

    @Test
    void aWriteAfterSeveralDeltasIsLaidOnOneCopyOfTheBoardWithoutAskingItsTime() {
        // Harm: every delta left a copy the next write read and laid on again, so a save cost a
        // few requests more for each look before it; or a save asking the board's time, which
        // cannot tell another's change just before the save.
        scene.projects.items.put(ORG + "/1", items(3));
        final Adapter adapter = new Adapter();
        String token = adapter.read(null).getLast().changes();
        movedOnGitHub(3, 2, changedAt);
        adapter.changes.forget();
        token = adapter.read(token).getLast().changes();
        movedOnGitHub(3, 3, changedAt.plusSeconds(1));
        adapter.changes.forget();
        adapter.read(token);
        final int fieldReads = scene.projects.reads("projectFields").size();

        final BoardCopies.Write write = adapter.copies.beforeWrite(call, adapter.holder());

        assertThat(write.targets()).as("one copy of the one board to lay on").hasSize(1);
        assertThat(scene.projects.reads("projectFields"))
                .as("the board's time not asked: the next delta walks the item list by its tags")
                .hasSize(fieldReads);
    }

    @Test
    void aChangeSomeoneElseMadeWhileTheAdapterWroteIsToldAtTheNextLook() {
        // Harm: a person's change made during the planner's save, covered by the board time the
        // save read back, never shown on the planner's board.
        scene.projects.items.put(ORG + "/1", items(40));
        final Adapter adapter = new Adapter();
        final String token = adapter.read(null).getLast().changes();
        final Instant foreign = changedAt.plusSeconds(5);
        final BoardCopies.Write write = adapter.copies.beforeWrite(call, adapter.holder());
        scene.projects.byNumber.put(
                REPOSITORY + "#1", onBoard(new Built("I_1", 1).issue(), done(changedAt)));
        movedOnGitHub(40, 1, changedAt);
        movedOnGitHub(40, 2, foreign);
        adapter.changes.forget();
        adapter.copies.afterWrite(call, write, List.of(REPOSITORY + "#1"));
        adapter.changes.forget();

        final List<IssuePage> pages = adapter.read(token);

        assertThat(references(pages))
                .as("the issue written and the one someone else moved meanwhile")
                .contains(REPOSITORY + "#1", REPOSITORY + "#2");
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("the other's change")
                .containsEntry("Status", "Done");
    }

    @Test
    void aChangeSomeoneElseMadeJustBeforeTheAdaptersLaterWriteIsToldAtTheNextLook() {
        // Harm: a person's change older than the issue the planner then saved, covered by the
        // save's time, so the planner's board misses it until the hourly check.
        scene.projects.items.put(ORG + "/1", items(40));
        final Adapter adapter = new Adapter();
        final String token = adapter.read(null).getLast().changes();
        final BoardCopies.Write write = adapter.copies.beforeWrite(call, adapter.holder());
        final Instant foreign = changedAt.plusSeconds(2);
        final Instant written = changedAt.plusSeconds(5);
        movedOnGitHub(40, 2, foreign);
        scene.projects.byNumber.put(
                REPOSITORY + "#1", onBoard(new Built("I_1", 1).issue(), done(written)));
        movedOnGitHub(40, 1, written);
        adapter.changes.forget();
        adapter.copies.afterWrite(call, write, List.of(REPOSITORY + "#1"));
        adapter.changes.forget();

        final List<IssuePage> pages = adapter.read(token);

        assertThat(references(pages))
                .as("the issue written and the one someone else moved before it")
                .contains(REPOSITORY + "#1", REPOSITORY + "#2");
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("the other's change")
                .containsEntry("Status", "Done");
    }

    @Test
    void aChangeSomeoneElseMadeWhileTheAdapterPutAnIssueOnTheBoardIsToldAtTheNextLook() {
        // Harm: a person's change made while the planner added an issue to the board, covered by
        // the board time the add read back, never shown on the planner's board.
        scene.projects.items.put(ORG + "/1", items(40));
        final Adapter adapter = new Adapter();
        final String token = adapter.read(null).getLast().changes();
        final Instant added = changedAt.plusSeconds(2);
        final Instant foreign = changedAt.plusSeconds(5);
        final BoardCopies.Write write = adapter.copies.beforeWrite(call, adapter.holder());
        final Built fresh = new Built("I_41", 41);
        scene.projects.byNumber.put(REPOSITORY + "#41", onBoard(fresh.issue(), List.of()));
        final List<GitHubGraphQl.ProjectItem> board =
                new ArrayList<>(scene.projects.items.get(ORG + "/1"));
        board.add(item(fresh.issue(), List.of()));
        scene.projects.items.put(ORG + "/1", board);
        scene.withBoardChangedAt(added);
        movedOnGitHub(41, 2, foreign);
        adapter.changes.forget();
        adapter.copies.afterWrite(call, write, List.of(REPOSITORY + "#41"));
        adapter.changes.forget();

        final List<IssuePage> pages = adapter.read(token);

        assertThat(references(pages))
                .as("the issue added and the one someone else moved meanwhile")
                .contains(REPOSITORY + "#41", REPOSITORY + "#2");
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("the other's change")
                .containsEntry("Status", "Done");
    }

    @Test
    void aFailureAnsweringTheLastPageGoesOnFromThatPageNotFromTheFirst() {
        // Harm: one failure on the last page of a serial walk read the whole board again.
        final List<GitHubGraphQl.ProjectItem> board = new ArrayList<>(items(150));
        final Built cut = new Built("I_120", 120);
        board.set(
                119,
                new GitHubGraphQl.ProjectItem(
                        "ITEM_I_120",
                        false,
                        java.time.Instant.parse("2026-12-09T10:00:00Z"),
                        cut.issue(),
                        List.of(),
                        new GitHubGraphQl.PageInfo(true, "v1"),
                        1));
        scene.projects.items.put(ORG + "/1", board);
        scene.projects.onBoard.put("I_120", onBoard(cut.issue(), List.of()));
        final Adapter adapter = new Adapter();
        final References.Project project = new References.Project(ORG, false, 1);
        final ProjectFieldsRead look = ProjectFieldsRead.read(call, project, pace);
        final BoardCopies.Copy copy =
                adapter.copies.forRead(call, adapter.holder(), project, look, now.get());
        scene.projects.readFailingOnce.put(
                "issueBoard", GitHubException.of(FailureKind.UNAVAILABLE, "Bad Gateway", null));
        final Instant until = call.deadline();
        assertThatThrownBy(() -> adapter.copies.advance(call, copy, Integer.MAX_VALUE, until))
                .as("the failure while the last page is answered")
                .isInstanceOf(ForgeIssuesRefused.class);

        final boolean ended = adapter.copies.advance(call, copy, Integer.MAX_VALUE, until);

        final List<FakeGitHubProjects.Read> pages = scene.projects.reads("projectItems");
        assertThat(ended).as("the walk ended").isTrue();
        assertThat(pages).as("the last page read again, the first not").hasSize(3);
        assertThat(pages.get(2).arguments().get(2))
                .as("the page read again is the last, from its cursor")
                .isNotNull();
        assertThat(adapter.copies.part(copy, 0, 200).issues()).as("every issue once").hasSize(150);
    }

    @Test
    void anUnfinishedCopyAWriteEndedHoldsUpNoNewCopyOfItsCredential() {
        // Harm: a walk cut by a save blocked every copy of the credential for ten minutes, each
        // whole read answered page by page from GitHub meanwhile.
        scene.projects.items.put(ORG + "/1", items(3));
        final Adapter adapter = new Adapter();
        final References.Project project = new References.Project(ORG, false, 1);
        final ProjectFieldsRead look = ProjectFieldsRead.read(call, project, pace);
        adapter.copies.forRead(call, adapter.holder(), project, look, now.get());
        adapter.copies.beforeWrite(call, adapter.holder());

        final BoardCopies.Copy copy =
                adapter.copies.forRead(call, adapter.holder(), project, look, now.get());

        assertThat(copy).as("a new copy, not a read page by page from GitHub").isNotNull();
    }

    @Test
    void aWholeReadAfterTheBoardMovedIsTheCopyBroughtUpToDateNotAWalk() {
        // Harm: every read without a token after any change on GitHub walks the whole board.
        scene.projects.items.put(ORG + "/1", items(250));
        final Adapter adapter = new Adapter();
        adapter.read(null);
        movedOnGitHub(250, 2, changedAt);
        adapter.changes.forget();
        final int itemReads = scene.projects.reads("projectItems").size();

        final List<IssuePage> pages = adapter.read(null);

        assertThat(references(pages)).as("the whole board").hasSize(250);
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("with the change")
                .containsEntry("Status", "Done");
        assertThat(walkedPages(itemReads)).as("no page of the board walked").isEmpty();
    }

    @Test
    void aTokenThatCannotBePlacedIsAnsweredWholeFromTheCopyNotByAWalk() {
        // Harm: a token the adapter cannot place, after a change, walks the whole board.
        scene.projects.items.put(ORG + "/1", items(250));
        final Adapter adapter = new Adapter();
        adapter.read(null);
        movedOnGitHub(250, 2, changedAt);
        adapter.changes.forget();
        final int itemReads = scene.projects.reads("projectItems").size();

        final List<IssuePage> pages = adapter.read("b2_not-a-token-of-this-adapter");

        assertThat(pages.get(0).delta()).as("answered whole").isFalse();
        assertThat(references(pages)).as("the whole board").hasSize(250);
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("with the change")
                .containsEntry("Status", "Done");
        assertThat(walkedPages(itemReads)).as("no page of the board walked").isEmpty();
    }

    @Test
    void aRestartedAdapterWithoutATokenBringsItsFileUpToDateInsteadOfWalking() {
        // Harm: a planner and adapter started on a later day walk the whole board for the first
        // view, though the adapter's file holds it but for a change.
        scene.projects.items.put(ORG + "/1", items(250));
        new Adapter().read(null);
        movedOnGitHub(250, 2, changedAt);
        final int itemReads = scene.projects.reads("projectItems").size();

        final List<IssuePage> pages = new Adapter().read(null);

        assertThat(references(pages)).as("the whole board").hasSize(250);
        assertThat(issue(pages, REPOSITORY + "#2").fields())
                .as("with the change")
                .containsEntry("Status", "Done");
        assertThat(walkedPages(itemReads)).as("no page of the board walked").isEmpty();
    }

    /** An adapter as shipped, its board read lines kept. */
    private GitHubIssues logged(final List<String> lines) {
        return new GitHubIssues(
                new IssueCall.Maker(
                        web -> scene.rest, web -> scene.projects, Duration.ofDays(1), clock),
                pace,
                new BoardChanges(pace),
                lines::add,
                new BoardCopyFiles(dir));
    }

    @Test
    void aWholeAnswerNamesItsCauseInItsLine() {
        // Harm: a whole read whose line names no cause cannot be told from a needed one.
        scene.projects.items.put(ORG + "/1", items(3));
        final List<String> lines = new ArrayList<>();

        logged(lines).board(new ForgeAccess(WEB, TOKEN), BOARD, BoardSide.BOARD, null, null, null);

        assertThat(lines)
                .as("the first opening's line says it is whole and why")
                .singleElement()
                .asString()
                .containsPattern("whole because no token; no copy yet");
    }

    @Test
    void aCopyFileThatCannotBeReadIsDroppedAndToldWithWhy() throws IOException {
        // Harm: a copy file lost without a word, so the whole read it causes is unexplained.
        scene.projects.items.put(ORG + "/1", items(3));
        logged(new ArrayList<>())
                .board(new ForgeAccess(WEB, TOKEN), BOARD, BoardSide.BOARD, null, null, null);
        try (Stream<Path> files = Files.list(dir)) {
            final Path file =
                    files.filter(one -> one.toString().endsWith(".board"))
                            .findFirst()
                            .orElseThrow();
            Files.write(file, "not a board at all".getBytes(StandardCharsets.UTF_8));
        }
        final List<String> lines = new ArrayList<>();

        logged(lines).board(new ForgeAccess(WEB, TOKEN), BOARD, BoardSide.BOARD, null, null, null);

        assertThat(lines)
                .as("the restart's line tells the file dropped and the whole answer's cause")
                .singleElement()
                .asString()
                .contains("copy file dropped: not a copy file")
                .containsPattern("whole because .*no copy yet");
    }

    @SuppressWarnings("unused")
    private static final GitHubGraphQl.PageInfo LAST = END;
}
