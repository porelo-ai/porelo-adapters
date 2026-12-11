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
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.View;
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

    /** The waits the soft refresh asked for, none of them real. */
    private final List<Duration> waits = new ArrayList<>();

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
        scene.tracker.waitingWith(waits::add);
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
                scene.projects.items.get(TrackerScene.ORG + "/1").size(),
                scene.projects.projects.get(TrackerScene.ORG + "/1").fields(),
                false,
                marks,
                Map.of(),
                FakeGitHubProjects.COST,
                Instant.now());
    }

    private static ChangeToken whole(final TrackerScene scene) {
        final BoardContent board = scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        return board.token();
    }

    private static Changes poll(final TrackerScene scene, final ChangeToken since) {
        return scene.tracker.read(new View.ChangedSince(since), Progress.NONE);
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
        final Instant at = Instant.parse("2026-12-10T09:00:00Z");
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

        final IssueRef story = new IssueRef(TrackerScene.REPOSITORY + "#1");
        assertThat(
                        scene.tracker
                                .read(new View.Issues(List.of(story), Set.of()), Progress.NONE)
                                .issues()
                                .get(story)
                                .children())
                .as("in GitHub's order")
                .containsExactly(
                        new IssueRef(TrackerScene.REPOSITORY + "#3"),
                        new IssueRef(TrackerScene.REPOSITORY + "#2"));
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

        final IssueRef story = new IssueRef(TrackerScene.REPOSITORY + "#1");
        assertThat(
                        scene.tracker
                                .read(new View.Issues(List.of(story), Set.of()), Progress.NONE)
                                .issues()
                                .get(story)
                                .children())
                .as("in GitHub's new order")
                .containsExactly(
                        new IssueRef(TrackerScene.REPOSITORY + "#3"),
                        new IssueRef(TrackerScene.REPOSITORY + "#2"));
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

        assertThat(refs(changes))
                .as("the issue changed, the others not")
                .containsExactly("porelo-ai/app#2");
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

        final Changes changes = poll(scene, token);

        assertThat(refs(changes)).as("the item moved").containsExactly("porelo-ai/app#1");
        assertThat(changes.changed().get(0).column()).as("its new column").isEqualTo("Done");
        assertThat(scene.projects.reads("projectItemStamps")).as("no times-only walk").isEmpty();
        assertThat(waits).as("the filter found it at once").isEmpty();
    }

    @Test
    void aFilterThatStaysEmptyIsAskedOnceMoreThenEveryItemsTimeIsCompared() {
        // Harm: GitHub's filter lags behind a change, and a soft refresh that trusts it misses it.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        projectTime = Instant.parse("2026-12-10T09:30:00Z");

        final Changes changes = poll(scene, token);

        assertThat(waits)
                .as("one wait for the filter's lag")
                .containsExactly(SoftRefresh.FILTER_LAG);
        assertThat(scene.projects.reads("projectItemStamps"))
                .as("then the times of every item")
                .hasSize(1);
        assertThat(changes.changed()).as("nothing differed").isEmpty();
    }

    @Test
    void anItemRemovedOnGitHubLeavesTheBoardThroughTheTimesOfEveryItem() {
        // Harm: an item removed by someone else stays on the planner's board.
        final TrackerScene scene = scene();
        final ChangeToken token = whole(scene);
        scene.projects.items.get(TrackerScene.ORG + "/1").removeIf(i -> i.id().equals("ITEM_I_2"));
        projectTime = Instant.parse("2026-12-10T09:30:00Z");

        final Changes changes = poll(scene, token);

        assertThat(waits).as("a fallen count needs no filter").isEmpty();
        assertThat(scene.projects.reads("projectItemStamps"))
                .as("the times of every item")
                .hasSize(1);
        assertThat(refs(changes)).as("the issue, now no item").containsExactly("porelo-ai/app#2");
        assertThat(changes.changed().get(0).column()).as("no column any more").isNull();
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
                .containsExactly("porelo-ai/app#3");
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
                .containsExactlyInAnyOrder("porelo-ai/app#1", "porelo-ai/app#2", "porelo-ai/app#3");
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

        assertThat(scene.projects.reads("projectItemStamps"))
                .as("the count stood, so every item's time is compared")
                .hasSize(1);
        assertThat(
                        changes.changed().stream()
                                .filter(i -> i.ref().value().equals("porelo-ai/app#2")))
                .as("the issue whose item left is no item")
                .singleElement()
                .matches(i -> !i.onBoard());
        assertThat(
                        changes.changed().stream()
                                .filter(i -> i.ref().value().equals("porelo-ai/app#3")))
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

        assertThat(scene.projects.reads("projectItemStamps"))
                .as("the count adds up, so no item's time is compared")
                .isEmpty();
        assertThat(changes.gone())
                .as("the old reference gone")
                .extracting(org.fuin.porelo.issues.api.model.IssueRef::value)
                .containsExactly("porelo-ai/app#2");
        assertThat(refs(changes))
                .as("the item under its new reference")
                .contains("porelo-ai/lib#9");
    }
}
