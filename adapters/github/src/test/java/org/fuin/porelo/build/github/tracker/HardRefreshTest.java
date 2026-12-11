package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueDependenciesSummary;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The hard refresh behind WholeBoard: the project read anew into its cache, which every other view
 * then answers from without asking GitHub, and which a failed read leaves as it was.
 */
class HardRefreshTest {

    @TempDir Path copies;

    private static Issue rest(final TrackerScene.Built built, final int blockers) {
        return Models.of(
                Issue.class,
                "nodeId",
                built.id,
                "id",
                (long) built.number,
                "number",
                built.number,
                "htmlUrl",
                URI.create(TrackerScene.WEB + built.repository + "/issues/" + built.number),
                "state",
                "open",
                "title",
                built.title,
                "labels",
                List.of(),
                "comments",
                0,
                "updatedAt",
                OffsetDateTime.ofInstant(TrackerScene.UPDATED, ZoneOffset.UTC),
                "user",
                Models.of(SimpleUser.class, "login", "alice"),
                "authorAssociation",
                AuthorAssociation.OWNER,
                "issueDependenciesSummary",
                Models.of(
                        IssueDependenciesSummary.class,
                        "blockedBy",
                        blockers,
                        "blocking",
                        0,
                        "totalBlockedBy",
                        blockers));
    }

    /** An item and an open issue that is none, in the project's one repository. */
    private TrackerScene scene() {
        final TrackerScene scene = new TrackerScene(copies);
        final TrackerScene.Built item = new TrackerScene.Built(1);
        scene.onBoard(item, TrackerScene.option("F_status", "Todo"));
        final TrackerScene.Built open = new TrackerScene.Built(2);
        scene.offBoard(open);
        final List<Issue> listed = new ArrayList<>();
        listed.add(rest(item, 0));
        listed.add(rest(open, 0));
        scene.rest.openIssues.put(TrackerScene.REPOSITORY, listed);
        return scene;
    }

    private static List<String> refs(final List<org.fuin.porelo.issues.api.model.Issue> issues) {
        return issues.stream().map(i -> i.ref().value()).toList();
    }

    @Test
    void aWholeBoardReadsTheProjectIntoTheCacheAndTheOtherViewsAskGitHubNothing() {
        final TrackerScene scene = scene();

        final BoardContent board = scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final int asked = scene.requests();

        assertThat(refs(board.issues()))
                .as("the item, then the open issue that is no item")
                .containsExactly("porelo-ai/app#1", "porelo-ai/app#2");
        assertThat(board.issues().get(0).column()).isEqualTo("Todo");
        scene.tracker.read(new View.Unlisted(), Progress.NONE);
        scene.tracker.read(new View.BoardSchema(), Progress.NONE);
        scene.tracker.read(
                new View.Issues(List.of(new IssueRef("porelo-ai/app#1")), Set.of()), Progress.NONE);
        assertThat(scene.requests())
                .as("Unlisted, BoardSchema and Issues answer from the cache")
                .isEqualTo(asked);
    }

    @Test
    void aSecondWholeBoardReadsGitHubAgain() {
        final TrackerScene scene = scene();
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final int first = scene.requests();

        scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        assertThat(scene.requests()).as("a person's reload reads anew").isEqualTo(2 * first);
    }

    @Test
    void aFailedListLeavesTheCacheAsItWasAndNamesNoToken() {
        final TrackerScene scene = scene();
        final BoardContent before = scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        scene.hidden.add(TrackerScene.REPOSITORY);

        assertThatThrownBy(() -> scene.tracker.read(new View.WholeBoard(), Progress.NONE))
                .as("the failure is answered")
                .satisfies(
                        e ->
                                assertThat(String.valueOf(e.getMessage()))
                                        .doesNotContain(TrackerScene.TOKEN));
        assertThat(refs(scene.tracker.read(new View.Unlisted(), Progress.NONE).issues()))
                .as("the cache holds what the read before it took")
                .containsExactly("porelo-ai/app#2");
        assertThat(before.issues()).hasSize(2);
    }

    @Test
    void aParentOutsideWithMoreSubIssuesThanOnePageAnswersThemAllInGitHubsOrder() {
        // Harm: a story outside the project's repositories with many sub-issues shows the ones
        // past GitHub's first page sorted by reference, not in GitHub's order.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new TrackerScene.Built(1), TrackerScene.option("F_status", "Todo"));
        final GitHubGraphQl.IssueParent story =
                new GitHubGraphQl.IssueParent("I_7", 7, "porelo-ai/other");
        for (int number = 2; number <= 4; number++) {
            final TrackerScene.Built child = new TrackerScene.Built(number);
            child.parent = story;
            scene.offBoard(child);
        }
        final TrackerScene.Built outside = new TrackerScene.Built(7);
        outside.repository = "porelo-ai/other";
        outside.children = List.of(TrackerScene.ref(4));
        outside.childrenPage = new GitHubGraphQl.PageInfo(true, "c1");
        outside.childrenTotal = 3;
        scene.projects.byNumber.put(
                "porelo-ai/other#7",
                new GitHubGraphQl.IssueOnBoard(
                        outside.issue(), null, List.of(), TrackerScene.END, 0, false));
        scene.projects.onBoard.put(
                TrackerScene.PROJECT_ID + " I_7",
                new GitHubGraphQl.IssueOnBoard(
                        outside.issue(), null, List.of(), TrackerScene.END, 0, false));
        scene.projects.subIssuePages.put(
                "I_7 c1",
                new GitHubGraphQl.ListPage<>(
                        List.of(TrackerScene.ref(3), TrackerScene.ref(2)),
                        TrackerScene.END,
                        FakeGitHubProjects.COST));

        final BoardContent board = scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        final IssueRef parent = new IssueRef("porelo-ai/other#7");
        assertThat(
                        scene.tracker
                                .read(new View.Issues(List.of(parent), Set.of()), Progress.NONE)
                                .issues()
                                .get(parent)
                                .children())
                .as("every page, in GitHub's order")
                .containsExactly(
                        new IssueRef("porelo-ai/app#4"),
                        new IssueRef("porelo-ai/app#3"),
                        new IssueRef("porelo-ai/app#2"));
        assertThat(board.issues()).as("the whole read").isNotEmpty();
    }

    @Test
    void storiesWithMoreSubIssuesThanGitHubReadsInOneRequestAreReadInSmallerRequests() {
        // Harm: GitHub finds a read of a hundred stories with their nested lists too costly, and
        // every whole read of a board of many stories with sub-issues fails.
        final TrackerScene scene = new TrackerScene(copies);
        final List<Integer> stories = List.of(10, 20, 30, 40, 50);
        for (final int story : stories) {
            final TrackerScene.Built parent = new TrackerScene.Built(story);
            parent.children = List.of(TrackerScene.ref(story + 2), TrackerScene.ref(story + 1));
            scene.onBoard(parent, TrackerScene.option("F_status", "Todo"));
            for (int child = story + 1; child <= story + 2; child++) {
                final TrackerScene.Built sub = new TrackerScene.Built(child);
                sub.parent =
                        new GitHubGraphQl.IssueParent(parent.id, story, TrackerScene.REPOSITORY);
                scene.offBoard(sub);
            }
        }
        scene.projects.mostIssuesPerRead = 2;

        scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        for (final int story : stories) {
            final IssueRef parent = new IssueRef("porelo-ai/app#" + story);
            assertThat(
                            scene.tracker
                                    .read(new View.Issues(List.of(parent), Set.of()), Progress.NONE)
                                    .issues()
                                    .get(parent)
                                    .children())
                    .as("the sub-issues of %s in GitHub's order", parent.value())
                    .containsExactly(
                            new IssueRef("porelo-ai/app#" + (story + 2)),
                            new IssueRef("porelo-ai/app#" + (story + 1)));
        }
    }

    @Test
    void aBlockerInARepositoryOutsideIsReadByItsIdAndAnswered() {
        final TrackerScene scene = scene();
        final TrackerScene.Built outside = new TrackerScene.Built(7);
        outside.repository = "porelo-ai/other";
        scene.offBoard(outside);
        final TrackerScene.Built blocked = new TrackerScene.Built(3);
        blocked.blockedBy =
                List.of(new GitHubGraphQl.IssueRef(outside.id, 7, 7, "porelo-ai/other"));
        scene.onBoard(blocked);
        final List<Issue> listed = scene.rest.openIssues.get(TrackerScene.REPOSITORY);
        listed.removeIf(issue -> issue.number() == 3);
        listed.add(rest(blocked, 1));

        final BoardContent board = scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        assertThat(refs(board.issues()))
                .as("the blocker outside the project's repositories is part of the board")
                .contains("porelo-ai/other#7");
        assertThat(
                        board.issues().stream()
                                .filter(i -> i.ref().value().equals("porelo-ai/app#3"))
                                .findFirst()
                                .orElseThrow()
                                .blockedBy())
                .containsExactly(new IssueRef("porelo-ai/other#7"));
    }
}
