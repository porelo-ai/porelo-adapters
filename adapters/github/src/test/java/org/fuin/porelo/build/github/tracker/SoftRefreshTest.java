package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.View;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The soft refresh behind ChangedSince: one quick check, then reads of only what moved, each change
 * answered once under a new token; a quiet project costs the quick check alone.
 */
class SoftRefreshTest {

    @TempDir Path copies;

    /** The project's time the quick check answers: never before any of its items' times. */
    private Instant projectTime = Instant.parse("2026-12-09T10:00:00Z");

    /** The time a set value moves its item and the project to. */
    private static final Instant SET_AT = Instant.parse("2026-12-10T09:00:00Z");

    /** A time before the day the filter asks from, so GitHub's lagging filter does not find it. */
    private static final Instant LAGGING = Instant.parse("2026-12-08T00:00:00Z");

    /** No soft refresh waits: a poll that takes longer waited for GitHub's filter. */
    private static final Duration NO_WAIT = Duration.ofSeconds(1);

    /** When GitHub answers the quick check; null for the moment it is asked. */
    private @Nullable Instant answeredAt;

    private final TrackerScene.Built item = new TrackerScene.Built(1);

    private final TrackerScene.Built other = new TrackerScene.Built(2);

    private final TrackerScene.Built open = new TrackerScene.Built(3);

    /** Two items and an open issue that is none, read whole once. */
    private TrackerScene scene() {
        final TrackerScene scene = new TrackerScene(copies);
        scene.projects.lookAnswers.clear();
        for (int look = 0; look < 64; look++) {
            scene.projects.lookAnswers.add(() -> look(scene));
        }
        scene.onBoard(item, TrackerScene.option("F_status", "Todo"));
        scene.onBoard(other, TrackerScene.option("F_status", "Todo"));
        scene.offBoard(open);
        scene.projects.openIds.put(
                TrackerScene.REPOSITORY, new ArrayList<>(List.of("I_1", "I_2", "I_3")));
        // GitHub answers an item's time alike in every read.
        scene.projects
                .items
                .get(TrackerScene.ORG + "/1")
                .forEach(i -> scene.projects.itemTimes.put(i.id(), i.updatedAt()));
        return scene;
    }

    /** The quick check as GitHub answers it from the scene's state. */
    private GitHubGraphQl.Look look(final TrackerScene scene) {
        final Map<String, GitHubGraphQl.RepositoryMark> marks = new HashMap<>();
        scene.rest.openIssues.forEach(
                (repository, issues) ->
                        marks.put(
                                repository,
                                new GitHubGraphQl.RepositoryMark(
                                        issues.stream()
                                                .map(i -> i.updatedAt().toInstant())
                                                .max(Instant::compareTo)
                                                .orElse(null),
                                        (int)
                                                issues.stream()
                                                        .filter(i -> "open".equals(i.state()))
                                                        .count())));
        return new GitHubGraphQl.Look(
                projectTime,
                // GitHub's count leaves archived items out.
                (int)
                        scene.projects.items.get(TrackerScene.ORG + "/1").stream()
                                .filter(each -> !each.archived())
                                .count(),
                scene.projects.projects.get(TrackerScene.ORG + "/1").fields(),
                false,
                marks,
                Map.of(),
                FakeGitHubProjects.COST,
                answeredAt == null ? Instant.now() : answeredAt);
    }

    private static ChangeToken whole(final TrackerScene scene) {
        final BoardContent board = scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        // The hard refresh reads every item's time and filtered pages of its own.
        scene.projects.forgetReads();
        return board.token();
    }

    private static Changes poll(final TrackerScene scene, final ChangeToken since) {
        return scene.tracker.read(new View.ChangedSince(since), Progress.NONE);
    }

    /** {@return the walks of every item's time, the reads of times without GitHub's filter} */
    private static List<FakeGitHubProjects.Read> walks(final TrackerScene scene) {
        return scene.projects.reads("projectItemStamps").stream()
                .filter(read -> read.arguments().get(4) == null)
                .toList();
    }

    /** {@return the item pages read with their values that GitHub's day filter selected} */
    private static long filteredValuePages(final TrackerScene scene) {
        return scene.projects.reads("projectItemValues").stream()
                .filter(read -> String.valueOf(read.arguments()).contains("updated:>="))
                .count();
    }

    private static List<String> refs(final Changes changes) {
        return changes.changed().stream().map(i -> i.ref().value()).toList();
    }

    /** Replaces an issue in its repository's list as GitHub now shows it. */
    private static void relist(final TrackerScene scene, final TrackerScene.Built built) {
        final List<Issue> listed = scene.rest.openIssues.get(built.repository);
        listed.removeIf(i -> i.number() == built.number);
        listed.add(TrackerScene.restIssue(built));
    }

    /** Sets an item's status anew on GitHub, moving the item and the project. */
    private void setStatus(
            final TrackerScene scene, final TrackerScene.Built built, final String status) {
        final List<GitHubGraphQl.ProjectItem> items =
                scene.projects.items.get(TrackerScene.ORG + "/1");
        final Instant at = SET_AT;
        final GitHubGraphQl.ItemValue value =
                new GitHubGraphQl.ItemValue("F_status", "O_" + status, status, null, null, at);
        for (int index = 0; index < items.size(); index++) {
            final GitHubGraphQl.ProjectItem held = items.get(index);
            if (held.id().equals("ITEM_" + built.id)) {
                items.set(
                        index,
                        new GitHubGraphQl.ProjectItem(
                                held.id(),
                                false,
                                at,
                                held.issue(),
                                List.of(value),
                                TrackerScene.END,
                                1));
                scene.projects.itemUpdatedAt.put(held.id(), at);
                scene.projects.itemTimes.put(held.id(), at);
                final GitHubGraphQl.IssueOnBoard on =
                        new GitHubGraphQl.IssueOnBoard(
                                built.issue(),
                                held.id(),
                                List.of(value),
                                TrackerScene.END,
                                1,
                                false);
                scene.projects.onBoard.put(TrackerScene.PROJECT_ID + " " + built.id, on);
            }
        }
        projectTime = at;
    }

    @Test
    void aQuietPollCostsOneRequestAndAnswersNothing() {
        // Harm: a planner polling every few seconds spends the rate limit on a board nobody
        // changed.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        final int asked = scene.requests();

        final Changes changes = poll(scene, token);

        assertThat(scene.requests() - asked).as("the quick check alone").isEqualTo(1);
        assertThat(changes.changed()).as("nothing moved").isEmpty();
        assertThat(changes.gone()).as("nothing left").isEmpty();
        assertThat(changes.whole()).as("a token the cache gave").isFalse();
    }

    @Test
    void subIssuesGivenAParentOnGitHubAreAnsweredInItsOrderThoughOnlyTheyChanged() {
        // Harm: issues added to a story on GitHub show sorted by reference, since only they,
        // not the story, are listed as changed.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        item.children = List.of(TrackerScene.ref(3), TrackerScene.ref(2));
        scene.projects.onBoard.put(
                TrackerScene.PROJECT_ID + " " + item.id,
                new GitHubGraphQl.IssueOnBoard(
                        item.issue(),
                        "ITEM_" + item.id,
                        List.of(TrackerScene.option("F_status", "Todo")),
                        TrackerScene.END,
                        1,
                        false));
        for (final TrackerScene.Built child : List.of(other, open)) {
            child.parent = new GitHubGraphQl.IssueParent("I_1", 1, TrackerScene.REPOSITORY);
            child.updated = Instant.parse("2026-12-10T08:00:00Z");
            relist(scene, child);
        }

        poll(scene, token);

        final IssueRef story = new IssueRef("app#1");
        assertThat(
                        scene.tracker
                                .read(new View.Issues(List.of(story), Set.of()), Progress.NONE)
                                .issues()
                                .get(story)
                                .children())
                .as("in GitHub's order")
                .containsExactly(new IssueRef("app#3"), new IssueRef("app#2"));
    }

    @Test
    void subIssuesReorderedOnGitHubAreAnsweredInTheirNewOrder() {
        // Harm: a story whose sub-issues someone reordered on GitHub keeps its old order on the
        // planner's board until a whole read.
        item.children = List.of(TrackerScene.ref(2), TrackerScene.ref(3));
        other.parent = new GitHubGraphQl.IssueParent("I_1", 1, TrackerScene.REPOSITORY);
        open.parent = new GitHubGraphQl.IssueParent("I_1", 1, TrackerScene.REPOSITORY);
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        item.children = List.of(TrackerScene.ref(3), TrackerScene.ref(2));
        item.updated = Instant.parse("2026-12-10T08:00:00Z");
        relist(scene, item);
        scene.projects.onBoard.put(
                TrackerScene.PROJECT_ID + " " + item.id,
                new GitHubGraphQl.IssueOnBoard(
                        item.issue(),
                        "ITEM_" + item.id,
                        List.of(TrackerScene.option("F_status", "Todo")),
                        TrackerScene.END,
                        1,
                        false));

        poll(scene, token);

        final IssueRef story = new IssueRef("app#1");
        assertThat(
                        scene.tracker
                                .read(new View.Issues(List.of(story), Set.of()), Progress.NONE)
                                .issues()
                                .get(story)
                                .children())
                .as("in GitHub's new order")
                .containsExactly(new IssueRef("app#3"), new IssueRef("app#2"));
    }

    @Test
    void aTitleChangedOnGitHubIsAnsweredAfterOneListOfItsRepository() {
        // Harm: a change by someone else never reaches the planner, which then judges a stale
        // issue.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        other.title = "Read the board again";
        other.updated = Instant.parse("2026-12-10T08:00:00Z");
        relist(scene, other);
        final int asked = scene.requests();

        final Changes changes = poll(scene, token);

        assertThat(refs(changes)).as("the issue changed, the others not").containsExactly("app#2");
        assertThat(changes.changed().get(0).title())
                .as("as GitHub now shows it")
                .isEqualTo("Read the board again");
        assertThat(changes.changed().get(0).column())
                .as("its item's values kept")
                .isEqualTo("Todo");
        assertThat(scene.requests() - asked).as("the quick check and one list page").isEqualTo(2);

        final Changes again = poll(scene, changes.token());
        assertThat(again.changed()).as("a change is answered once").isEmpty();
    }

    @Test
    void aValueSetOnGitHubIsAnsweredByTheItemFilterAlone() {
        // Harm: a column moved by someone else stays old in the planner until a whole read.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        setStatus(scene, item, "Done");
        final int asked = scene.requests();

        final Changes changes = poll(scene, token);

        assertThat(refs(changes)).as("the item moved").containsExactly("app#1");
        assertThat(changes.changed().get(0).column()).as("its new column").isEqualTo("Done");
        assertThat(walks(scene)).as("no walk of every item's time").isEmpty();
        assertThat(scene.requests() - asked)
                .as("the quick check, the day's times and the one newer item read by id")
                .isEqualTo(3);
    }

    @Test
    void aMovedProjectTimeReadsTheDaysTimesAndOnlyTheNewerItemsValues() {
        // Harm: every write after the adapter's own write first reads every item changed that day
        // with all its values, seconds before each write on a busy board.
        final TrackerScene scene = scene();
        final Instant held = Instant.parse("2026-12-09T10:00:00Z");
        for (int number = 10; number < 160; number++) {
            scene.onBoard(new TrackerScene.Built(number), TrackerScene.option("F_status", "Todo"));
            scene.projects.itemTimes.put("ITEM_I_" + number, held);
            // GitHub's filter finds each changed on the day the cache's project time falls on.
            scene.projects.itemUpdatedAt.put("ITEM_I_" + number, held);
        }
        final ChangeToken token = whole(scene);
        setStatus(scene, item, "Done");
        final int asked = scene.requests();

        final Changes changes = poll(scene, token);

        assertThat(refs(changes)).as("the newer item").containsExactly("app#1");
        assertThat(changes.changed().get(0).column()).as("its new column").isEqualTo("Done");
        assertThat(scene.projects.reads("projectItemStamps"))
                .as("two pages of the day's times")
                .hasSize(2)
                .allMatch(
                        read -> String.valueOf(read.arguments()).contains("updated:>=2026-12-09"));
        assertThat(scene.projects.reads("issueBoard"))
                .as("one read by id, of the newer item alone")
                .singleElement()
                .extracting(read -> read.arguments().get(0))
                .isEqualTo(List.of("I_1"));
        assertThat(filteredValuePages(scene)).as("no item page with values").isZero();
        assertThat(scene.requests() - asked)
                .as("the quick check, two pages of times and one read by id")
                .isEqualTo(4);
    }

    @Test
    void theNewerItemsReadByIdGitHubFindsTooCostlyAreReadInSmallerRequests() {
        // Harm: on a busy day GitHub finds a read of the newer items with their values too
        // costly, and every soft refresh, and so every write, fails.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        setStatus(scene, item, "Done");
        setStatus(scene, other, "Done");
        scene.projects.mostIssuesPerRead = 1;

        final Changes changes = poll(scene, token);

        assertThat(refs(changes))
                .as("both newer items, read one a request")
                .containsExactlyInAnyOrder("app#1", "app#2");
    }

    @Test
    void anotherPersonsChangeBetweenTwoOwnWritesIsInTheCacheBeforeTheSecondWriteIsChecked() {
        // Harm: the second of two writes goes over a change someone else made after the first.
        final TrackerScene scene = scene();
        final BoardContent board = scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        scene.projects.forgetReads();
        final org.fuin.porelo.issues.api.model.Issue seen =
                board.issues().stream()
                        .filter(i -> i.ref().value().equals("app#2"))
                        .findFirst()
                        .orElseThrow();
        answerMove(scene);
        assertThat(scene.tracker.execute(List.of(move("first", 1, "Done")), Duration.ofMinutes(5)))
                .as("the first own write")
                .singleElement()
                .isInstanceOf(BatchResult.Written.class);
        // GitHub shows the own write, and someone else then moves the other item.
        setStatus(scene, item, "Done");
        setStatus(scene, other, "Done");

        final List<BatchResult> second =
                scene.tracker.execute(
                        List.of(
                                new org.fuin.porelo.issues.api.command.Batch(
                                        new BatchId("second"),
                                        List.of(
                                                org.fuin.porelo.issues.api.command.Expectation
                                                        .unchanged(
                                                                seen.ref(),
                                                                seen.version(),
                                                                org.fuin.porelo.issues.api.model
                                                                        .Part.Own.COLUMN)),
                                        List.of(
                                                new Command.MoveTo(
                                                        new CommandId("m2"),
                                                        new IssueRef("app#1"),
                                                        "Todo")))),
                        Duration.ofMinutes(5));

        assertThat(second)
                .as("the other person's move seen before the second write")
                .singleElement()
                .isInstanceOfSatisfying(
                        BatchResult.Conflict.class,
                        conflict ->
                                assertThat(conflict.issues())
                                        .as("the other item as it now stands")
                                        .singleElement()
                                        .extracting(org.fuin.porelo.issues.api.model.Issue::column)
                                        .isEqualTo("Done"));
        assertThat(filteredValuePages(scene)).as("no item page with values").isZero();
    }

    /** Makes GitHub answer a move with the first item as it stands after the move. */
    private void answerMove(final TrackerScene scene) {
        final GitHubGraphQl.ProjectItem moved =
                new GitHubGraphQl.ProjectItem(
                        "ITEM_I_1",
                        false,
                        SET_AT,
                        item.issue(),
                        List.of(
                                new GitHubGraphQl.ItemValue(
                                        "F_status", "O_Done", "Done", null, null, SET_AT)),
                        TrackerScene.END,
                        1);
        scene.projects.readBackAnswers.add(
                changes ->
                        new GitHubGraphQl.Written(
                                new Batch<>(
                                        changes.stream()
                                                .map(change -> Batch.Outcome.of(moved))
                                                .toList(),
                                        null,
                                        Duration.ofSeconds(1)),
                                null));
    }

    /** {@return a batch moving one issue of the repository to a column} */
    private static org.fuin.porelo.issues.api.command.Batch move(
            final String id, final int number, final String column) {
        return new org.fuin.porelo.issues.api.command.Batch(
                new BatchId(id),
                List.of(
                        new Command.MoveTo(
                                new CommandId(id), new IssueRef("app#" + number), column)));
    }

    @Test
    void thePollAfterTheAdaptersOwnWriteAsksTheQuickCheckAndTheFilterOnceWithoutWaiting() {
        // Harm: every poll after the planner's own move waits for GitHub's filter and asks it
        // again, holding the planner for seconds and spending the rate limit on a change it made.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        // GitHub answers the move with the item as it now stands, its time the project's new one.
        final GitHubGraphQl.ProjectItem moved =
                new GitHubGraphQl.ProjectItem(
                        "ITEM_I_1",
                        false,
                        SET_AT,
                        item.issue(),
                        List.of(
                                new GitHubGraphQl.ItemValue(
                                        "F_status", "O_Done", "Done", null, null, SET_AT)),
                        TrackerScene.END,
                        1);
        scene.projects.readBackAnswers.add(
                changes ->
                        new GitHubGraphQl.Written(
                                new Batch<>(
                                        changes.stream()
                                                .map(change -> Batch.Outcome.of(moved))
                                                .toList(),
                                        null,
                                        Duration.ofSeconds(1)),
                                null));
        final List<BatchResult> written =
                scene.tracker.execute(
                        List.of(
                                new org.fuin.porelo.issues.api.command.Batch(
                                        new BatchId("move"),
                                        List.of(
                                                new Command.MoveTo(
                                                        new CommandId("m"),
                                                        new IssueRef("app#1"),
                                                        "Done")))),
                        Duration.ofMinutes(5));
        assertThat(written)
                .as("the move written")
                .singleElement()
                .isInstanceOf(BatchResult.Written.class);
        // GitHub shows the move, the project's time it moved and the item in its filter, at the
        // time the write's answer laid in the cache, so the item is no newer than the cache's.
        setStatus(scene, item, "Done");
        final int asked = scene.requests();
        final long started = System.nanoTime();

        poll(scene, token);

        final Duration took = Duration.ofNanos(System.nanoTime() - started);
        assertThat(scene.requests() - asked)
                .as("the quick check and the day's times, the written item no newer")
                .isEqualTo(2);
        assertThat(filteredValuePages(scene)).as("no item page with values").isZero();
        assertThat(took).as("no wait for the filter").isLessThan(NO_WAIT);
        final int again = scene.requests();
        poll(scene, token);
        assertThat(scene.requests() - again)
                .as("the moved time taken, so the next poll costs the quick check alone")
                .isEqualTo(1);
    }

    @Test
    void
            aPollWithinTheFiltersLagOfTheOwnWriteHoldsTheTimeForAnotherChangeTheFilterDoesNotShowYet() {
        // Harm: someone else's change made in the seconds before the planner's own write, which
        // GitHub's filter does not show yet, is missed for good once the written item's time is
        // taken.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        setStatus(scene, item, "Done");
        // Asked twenty seconds after the change: within the filter's lag.
        answeredAt = SET_AT.plusSeconds(20);

        final Changes first = poll(scene, token);
        final int again = scene.requests();
        poll(scene, first.token());

        assertThat(refs(first)).as("the item the filter shows").containsExactly("app#1");
        assertThat(scene.requests() - again)
                .as("the time held, so the next poll asks the filter again")
                .isEqualTo(2);
    }

    @Test
    void aMovedProjectTimeTheFilterDoesNotExplainIsAskedAgainAtTheNextPollWithoutWaiting() {
        // Harm: GitHub's filter lags behind a change: a soft refresh that takes the moved time
        // misses the change for good, and one that waits for the filter holds the planner for
        // seconds.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        setStatus(scene, item, "Done");
        scene.projects.itemUpdatedAt.put("ITEM_I_1", LAGGING);
        // Asked half a minute after the change: past settling, within the filter's lag.
        answeredAt = SET_AT.plusSeconds(30);
        final int asked = scene.requests();
        final long started = System.nanoTime();

        final Changes first = poll(scene, token);

        final Duration took = Duration.ofNanos(System.nanoTime() - started);
        assertThat(scene.requests() - asked).as("the quick check and the day's times").isEqualTo(2);
        assertThat(took).as("no wait for the filter").isLessThan(NO_WAIT);
        assertThat(walks(scene))
                .as("no walk of every item's time for a filter that found nothing")
                .isEmpty();
        assertThat(first.changed()).as("nothing found yet").isEmpty();

        // GitHub's filter catches up.
        scene.projects.itemUpdatedAt.put("ITEM_I_1", SET_AT);
        final int again = scene.requests();
        final Changes second = poll(scene, first.token());

        assertThat(scene.requests() - again)
                .as("the time held, so the filter is asked again, and the newer item read by id")
                .isEqualTo(3);
        assertThat(refs(second)).as("the item moved").containsExactly("app#1");
        assertThat(second.changed().get(0).column()).as("its new column").isEqualTo("Done");
    }

    @Test
    void aMovedProjectTimeTheFilterShowsNoItemForPastItsLagReadsEveryItemsTimeOnce() {
        // Harm: a change the filter never shows is lost for a week, or a project's title edited
        // once costs a second request at every poll after.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        projectTime = SET_AT;
        answeredAt = SET_AT.plus(SoftRefresh.FILTER_CATCH_UP).plusSeconds(1);

        final Changes first = poll(scene, token);
        final int asked = scene.requests();
        final Changes second = poll(scene, first.token());

        assertThat(walks(scene))
                .as("an empty filter past its lag: every item's time, once")
                .hasSize(1);
        assertThat(first.changed()).as("no item changed").isEmpty();
        assertThat(scene.requests() - asked)
                .as("the moved time taken, so the next poll is the quick check alone")
                .isEqualTo(1);
        assertThat(second.changed()).as("still nothing").isEmpty();
    }

    @Test
    void anItemRemovedOnGitHubLeavesTheBoardThroughTheTimesOfEveryItem() {
        // Harm: an item removed by someone else stays on the planner's board.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        scene.projects.items.get(TrackerScene.ORG + "/1").removeIf(i -> i.id().equals("ITEM_I_2"));
        projectTime = Instant.parse("2026-12-10T09:30:00Z");

        final Changes changes = poll(scene, token);

        final long filtered =
                scene.projects.reads("projectItemValues").stream()
                        .filter(r -> r.arguments().toString().contains("updated:>="))
                        .count();
        assertThat(filtered).as("a fallen count needs no filter").isZero();
        assertThat(walks(scene)).as("the times of every item").hasSize(1);
        assertThat(refs(changes)).as("the issue, now no item").containsExactly("app#2");
        assertThat(changes.changed().get(0).column()).as("no column any more").isNull();
    }

    @Test
    void anArchivedClosedSubIssueChangesItsParentSinceAToken() {
        // Harm: a story keeps naming a closed sub-issue whose item was archived, which no answer
        // holds any more, and the planner warns that it lies outside the project.
        item.children = List.of(TrackerScene.ref(2));
        other.parent = new GitHubGraphQl.IssueParent("I_1", 1, TrackerScene.REPOSITORY);
        other.state = "CLOSED";
        final TrackerScene scene = scene();
        scene.projects.openIds.get(TrackerScene.REPOSITORY).remove("I_2");
        final ChangeToken token = whole(scene);
        scene.projects.items.get(TrackerScene.ORG + "/1").removeIf(i -> i.id().equals("ITEM_I_2"));
        projectTime = Instant.parse("2026-12-10T09:30:00Z");

        final Changes changes = poll(scene, token);

        assertThat(changes.changed().stream().filter(i -> i.ref().value().equals("app#1")))
                .as("the story, without its archived sub-issue")
                .singleElement()
                .matches(i -> i.children().isEmpty(), "names no sub-issue");
    }

    @Test
    void anIssueClosedAndGoneFromTheOpenListIsAnsweredGone() {
        // Harm: an issue deleted or moved away on GitHub stays on the planner's board for good.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        scene.rest.openIssues.get(TrackerScene.REPOSITORY).removeIf(i -> i.number() == 3);
        scene.projects.openIds.get(TrackerScene.REPOSITORY).remove("I_3");

        final Changes changes = poll(scene, token);

        assertThat(changes.gone())
                .as("the issue no longer on GitHub")
                .extracting(org.fuin.porelo.issues.api.model.IssueRef::value)
                .containsExactly("app#3");
        assertThat(scene.projects.reads("openIssueIds")).as("the open ids read once").hasSize(1);
    }

    @Test
    void aTokenOfAnotherCacheIsAnsweredWholeWithoutAnError() {
        // Harm: a planner holding a token from before a restart or a reload is refused or misses
        // changes.
        final TrackerScene scene = scene();
        whole(scene);

        final Changes changes =
                poll(scene, new ChangeToken("t1:00000000-0000-0000-0000-000000000000:5"));

        assertThat(changes.whole()).as("answered whole").isTrue();
        assertThat(refs(changes))
                .as("every issue on the board")
                .containsExactlyInAnyOrder("app#1", "app#2", "app#3");
    }

    @Test
    void aCommentAloneMovesNoVersionAndIsNotTold() {
        // Harm: every comment on GitHub is told as a change, and the planner re-judges the issue.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        other.updated = Instant.parse("2026-12-10T08:00:00Z");
        relist(scene, other);

        final Changes changes = poll(scene, token);

        assertThat(changes.changed()).as("only GitHub's time moved").isEmpty();
    }

    @Test
    void anItemSwappedForAnotherLeavesTheBoardThoughTheCountStands() {
        // Harm: an item removed while another is added stays on the planner's board for good.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        final List<GitHubGraphQl.ProjectItem> items =
                scene.projects.items.get(TrackerScene.ORG + "/1");
        items.removeIf(i -> i.id().equals("ITEM_I_2"));
        final Instant at = Instant.parse("2026-12-10T09:00:00Z");
        open.updated = at;
        final GitHubGraphQl.BoardIssue added = open.issue();
        items.add(
                new GitHubGraphQl.ProjectItem(
                        "ITEM_I_3", false, at, added, List.of(), TrackerScene.END, 0));
        scene.projects.itemTimes.put("ITEM_I_3", at);
        scene.projects.itemUpdatedAt.put("ITEM_I_3", at);
        scene.projects.onBoard.put(
                TrackerScene.PROJECT_ID + " I_3",
                new GitHubGraphQl.IssueOnBoard(
                        added, "ITEM_I_3", List.of(), TrackerScene.END, 0, false));
        relist(scene, open);
        projectTime = at;

        final Changes changes = poll(scene, token);

        assertThat(walks(scene)).as("the count stood, so every item's time is compared").hasSize(1);
        assertThat(changes.changed().stream().filter(i -> i.ref().value().equals("app#2")))
                .as("the issue whose item left is no item")
                .singleElement()
                .matches(i -> !i.onBoard());
        assertThat(changes.changed().stream().filter(i -> i.ref().value().equals("app#3")))
                .as("the issue added is an item")
                .singleElement()
                .matches(i -> i.onBoard());
    }

    @Test
    void anIssueTransferredOutOfTheRepositoriesKeepsItsItemWithoutReadingEveryItemsTime() {
        // Harm: every poll after a transfer reads the times of the whole board, tens of requests
        // on a large one.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        final Instant at = Instant.parse("2026-12-10T09:00:00Z");
        scene.rest.openIssues.get(TrackerScene.REPOSITORY).removeIf(i -> i.number() == 2);
        scene.projects.openIds.get(TrackerScene.REPOSITORY).remove("I_2");
        final TrackerScene.Built moved = new TrackerScene.Built(9);
        moved.repository = TrackerScene.ORG + "/lib";
        moved.updated = at;
        final List<GitHubGraphQl.ProjectItem> items =
                scene.projects.items.get(TrackerScene.ORG + "/1");
        items.removeIf(i -> i.id().equals("ITEM_I_2"));
        items.add(
                new GitHubGraphQl.ProjectItem(
                        "ITEM_I_2", false, at, moved.issue(), List.of(), TrackerScene.END, 0));
        scene.projects.itemTimes.put("ITEM_I_2", at);
        scene.projects.itemUpdatedAt.put("ITEM_I_2", at);
        scene.projects.onBoard.put(
                TrackerScene.PROJECT_ID + " " + moved.id,
                new GitHubGraphQl.IssueOnBoard(
                        moved.issue(), "ITEM_I_2", List.of(), TrackerScene.END, 0, false));
        projectTime = at;

        final Changes changes = poll(scene, token);

        assertThat(walks(scene)).as("the count adds up, so no item's time is compared").isEmpty();
        assertThat(changes.gone())
                .as("the old reference gone")
                .extracting(org.fuin.porelo.issues.api.model.IssueRef::value)
                .containsExactly("app#2");
        assertThat(refs(changes)).as("the item under its new reference").contains("lib#9");
    }

    @Test
    void anItemArchivedTheDayTheFilterAsksForIsNoItemThoughAnotherCameInItsPlace() {
        // Harm: an archived issue stays on the planner's board, since GitHub's count is the same
        // and the filter names it among the day's items.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        setStatus(scene, item, "Todo");
        final List<GitHubGraphQl.ProjectItem> items =
                scene.projects.items.get(TrackerScene.ORG + "/1");
        final GitHubGraphQl.ProjectItem was =
                items.stream().filter(i -> i.id().equals("ITEM_I_1")).findFirst().orElseThrow();
        items.set(
                items.indexOf(was),
                new GitHubGraphQl.ProjectItem(
                        was.id(),
                        true,
                        was.updatedAt(),
                        was.issue(),
                        was.values(),
                        was.valuesPage(),
                        was.valueCount()));
        scene.projects.onBoard.put(
                TrackerScene.PROJECT_ID + " " + item.id,
                new GitHubGraphQl.IssueOnBoard(
                        item.issue(), was.id(), was.values(), TrackerScene.END, 1, true));
        final TrackerScene.Built added = new TrackerScene.Built(4);
        scene.onBoard(added, TrackerScene.option("F_status", "Todo"));
        scene.projects.openIds.get(TrackerScene.REPOSITORY).add("I_4");
        scene.projects.itemTimes.put("ITEM_I_4", SET_AT);
        scene.projects.itemUpdatedAt.put("ITEM_I_4", SET_AT);

        final Changes changes = poll(scene, token);

        assertThat(changes.changed())
                .as("the archived one as no item, the added one as an item")
                .extracting(i -> i.ref().value(), i -> i.onBoard())
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple("app#1", false),
                        org.assertj.core.groups.Tuple.tuple("app#4", true));
        assertThat(walks(scene)).as("no walk of every item's time").isEmpty();
    }

    @Test
    void moreThanAHundredNewerItemsAreReadByIdInSeveralRequestsAndAllLand() {
        // Harm: a hundred and more items moved at once are refused by GitHub as one read, or
        // those past the first hundred keep their old column.
        final TrackerScene scene = scene();
        final List<TrackerScene.Built> many = new ArrayList<>();
        for (int number = 10; number < 130; number++) {
            final TrackerScene.Built built = new TrackerScene.Built(number);
            many.add(built);
            scene.onBoard(built, TrackerScene.option("F_status", "Todo"));
            scene.projects.itemTimes.put("ITEM_" + built.id, Instant.parse("2026-12-09T10:00:00Z"));
        }
        final ChangeToken token = whole(scene);
        many.forEach(built -> setStatus(scene, built, "Done"));

        final Changes changes = poll(scene, token);

        assertThat(changes.changed()).as("every newer item").hasSize(120);
        assertThat(changes.changed())
                .as("each in its new column")
                .allMatch(i -> "Done".equals(i.column()));
        assertThat(scene.projects.reads("issueBoard"))
                .as("two reads by id, none of more than a hundred")
                .hasSize(2)
                .allSatisfy(
                        read ->
                                assertThat((List<?>) read.arguments().get(0))
                                        .hasSizeLessThanOrEqualTo(100));
        assertThat(walks(scene)).as("no walk of every item's time").isEmpty();
    }
}
