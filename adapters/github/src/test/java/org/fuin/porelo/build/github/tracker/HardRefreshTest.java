package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueDependenciesSummary;
import org.fuin.porelo.forge.github.model.IssuePullRequest;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.View;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The hard refresh behind WholeBoard: the project read anew into its cache, which every other view
 * then answers from without asking GitHub, and which a failed read leaves as it was.
 */
class HardRefreshTest {

    @TempDir Path copies;

    private static Issue rest(final TrackerScene.Built built, final int blockers) {
        return rest(built, blockers, "open", TrackerScene.UPDATED, null);
    }

    /**
     * An issue as GitHub's REST list shows it, of the state and time given.
     *
     * @param pull What marks it a pull request; null for an issue.
     */
    private static Issue rest(
            final TrackerScene.Built built,
            final int blockers,
            final String state,
            final Instant updated,
            final @Nullable IssuePullRequest pull) {
        return Models.of(
                Issue.class,
                "pullRequest",
                pull,
                "nodeId",
                built.id,
                "id",
                (long) built.number,
                "number",
                built.number,
                "htmlUrl",
                URI.create(TrackerScene.WEB + built.repository + "/issues/" + built.number),
                "state",
                state,
                "title",
                built.title,
                "labels",
                List.of(),
                "comments",
                0,
                "updatedAt",
                OffsetDateTime.ofInstant(updated, ZoneOffset.UTC),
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
    void aSecondWholeBoardAnswersFromTheCacheAloneAndAReloadReadsGitHubAgain() {
        // Harm: every whole read of a large board reads all its pages anew for minutes, or a
        // person's reload answers from the cache and never shows what changed on GitHub.
        final TrackerScene scene = scene();
        scene.quiet();
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final int pages = scene.projects.calls("projectItemValues").size();

        final int asked = scene.requests();
        final BoardContent again = scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        assertThat(scene.requests())
                .as("a whole read on a warm cache asks GitHub nothing")
                .isEqualTo(asked);
        assertThat(refs(again.issues()))
                .as("the board from the cache")
                .containsExactly("porelo-ai/app#1", "porelo-ai/app#2");

        scene.tracker.read(new View.Reload(), Progress.NONE);

        assertThat(scene.projects.calls("projectItemValues"))
                .as("a person's reload reads the pages anew")
                .hasSize(2 * pages);
    }

    @Test
    void aWholeBoardAfterARestartAnswersFromTheCacheFileAndAsksGitHubNothing() {
        // Harm: each start of the planner reads a large board whole for minutes, although the
        // cache file holds it.
        final TrackerScene scene = scene();
        scene.quiet();
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final int pages = scene.projects.calls("projectItemValues").size();
        assertThat(pages).as("the first read reads the pages").isPositive();

        final int asked = scene.requests();
        final BoardContent after = scene.restarted().read(new View.WholeBoard(), Progress.NONE);

        assertThat(scene.requests())
                .as("the restarted process answers from the cache file and asks GitHub nothing")
                .isEqualTo(asked);
        assertThat(refs(after.issues()))
                .as("the board from the cache file")
                .containsExactly("porelo-ai/app#1", "porelo-ai/app#2");
        assertThat(after.issues().get(0).column()).isEqualTo("Todo");
    }

    @Test
    void aFailedListLeavesTheCacheAsItWasAndNamesNoToken() {
        final TrackerScene scene = scene();
        final BoardContent before = scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        scene.hidden.add(TrackerScene.REPOSITORY);

        assertThatThrownBy(() -> scene.tracker.read(new View.Reload(), Progress.NONE))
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
    void storiesOffTheBoardThatGitHubFindsTooCostlyToReadAtOnceAreReadInSmallerRequests() {
        // Harm: GitHub finds a read of a hundred stories with their nested lists too costly, and
        // every whole read of a board of many stories with sub-issues off the board fails.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new TrackerScene.Built(1), TrackerScene.option("F_status", "Todo"));
        final List<Integer> stories = List.of(10, 20, 30, 40, 50);
        for (final int story : stories) {
            final TrackerScene.Built parent = new TrackerScene.Built(story);
            parent.children = List.of(TrackerScene.ref(story + 2), TrackerScene.ref(story + 1));
            scene.offBoard(parent);
            for (int child = story + 1; child <= story + 2; child++) {
                final TrackerScene.Built sub = new TrackerScene.Built(child);
                sub.parent =
                        new GitHubGraphQl.IssueParent(parent.id, story, TrackerScene.REPOSITORY);
                scene.offBoard(sub);
            }
        }
        scene.projects.mostIssuesPerRead = 2;

        scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        assertThat(scene.projects.calls("issueBoard"))
                .as("the stories' links read by id, in requests GitHub answers at last")
                .isNotEmpty()
                .last()
                .satisfies(
                        call -> assertThat((List<?>) call.arguments().get(0)).hasSizeLessThan(3));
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
    void aWholeReadOfABoardOfStoriesWithSubIssuesSendsItsPagesListsAndOneLinksReadAHundred() {
        // Harm: a whole read of a large board reads every story's links again, a hundred issues a
        // request in turn, and takes several times as long as its pages and lists alone.
        final TrackerScene scene = new TrackerScene(copies);
        final int stories = 300;
        final int perStory = 6;
        int next = stories + 1;
        for (int number = 1; number <= stories; number++) {
            final TrackerScene.Built story = new TrackerScene.Built(number);
            story.type = "Story";
            final List<TrackerScene.Built> children = new ArrayList<>();
            for (int child = 0; child < perStory; child++) {
                final TrackerScene.Built sub = new TrackerScene.Built(next++);
                sub.parent =
                        new GitHubGraphQl.IssueParent(story.id, story.number, story.repository);
                children.add(sub);
            }
            // The second sub-issue waits for the first.
            children.get(1).blockedBy = List.of(TrackerScene.ref(children.get(0).number));
            // GitHub's order of the sub-issues, which is not their numbers'.
            story.children =
                    children.reversed().stream().map(c -> TrackerScene.ref(c.number)).toList();
            scene.onBoard(story);
            children.forEach(scene::onBoard);
        }
        final int issues = stories * (1 + perStory);
        final int pages = (issues + 99) / 100;

        scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        // Every story has sub-issues, and the second sub-issue of each waits for the first.
        final int linked = stories * 2;
        assertThat(scene.projects.calls("issueBoard"))
                .as("the links of the issues whose counts name any, a hundred a request")
                .hasSize((linked + 99) / 100);
        assertThat(scene.requests())
                .as(
                        "the fields, one look before the items, the item pages, the"
                                + " organization's issue fields, the repository's list and the"
                                + " links")
                .isEqualTo(1 + 1 + pages + 1 + pages + (linked + 99) / 100);
        final IssueRef first = new IssueRef("porelo-ai/app#1");
        assertThat(
                        scene.tracker
                                .read(new View.Issues(List.of(first), Set.of()), Progress.NONE)
                                .issues()
                                .get(first)
                                .children())
                .as("in GitHub's order")
                .containsExactly(
                        new IssueRef("porelo-ai/app#306"),
                        new IssueRef("porelo-ai/app#305"),
                        new IssueRef("porelo-ai/app#304"),
                        new IssueRef("porelo-ai/app#303"),
                        new IssueRef("porelo-ai/app#302"),
                        new IssueRef("porelo-ai/app#301"));
        final IssueRef waiting = new IssueRef("porelo-ai/app#302");
        assertThat(
                        scene.tracker
                                .read(new View.Issues(List.of(waiting), Set.of()), Progress.NONE)
                                .issues()
                                .get(waiting)
                                .blockedBy())
                .containsExactly(new IssueRef("porelo-ai/app#301"));
    }

    @Test
    void anItemPageGitHubFindsTooCostlyIsAskedAgainWithFewerItems() {
        // Harm: GitHub finds a page of a hundred items with their sub-issues and blockers too
        // costly, and every whole read of the board fails.
        final TrackerScene scene = new TrackerScene(copies);
        for (int number = 1; number <= 5; number++) {
            scene.onBoard(new TrackerScene.Built(number), TrackerScene.option("F_status", "Todo"));
        }
        scene.projects.mostItemsPerPage = 2;

        final BoardContent board = scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        assertThat(refs(board.issues()))
                .as("every item, in the project's order")
                .containsExactly(
                        "porelo-ai/app#1",
                        "porelo-ai/app#2",
                        "porelo-ai/app#3",
                        "porelo-ai/app#4",
                        "porelo-ai/app#5");
    }

    @Test
    void aStoryOnTheBoardWhoseItemShowsPartOfItsLinksIsReadByIdWithAllOfThem() {
        // Harm: a story on the board with more sub-issues or blockers than its item's first page
        // shows keeps only that page.
        final TrackerScene scene = new TrackerScene(copies);
        final TrackerScene.Built story = new TrackerScene.Built(1);
        story.children = List.of(TrackerScene.ref(4));
        story.childrenPage = new GitHubGraphQl.PageInfo(true, "c1");
        story.childrenTotal = 3;
        story.blockedBy = List.of(TrackerScene.ref(5));
        scene.onBoard(story, TrackerScene.option("F_status", "Todo"));
        for (int number = 2; number <= 4; number++) {
            final TrackerScene.Built child = new TrackerScene.Built(number);
            child.parent = new GitHubGraphQl.IssueParent(story.id, 1, TrackerScene.REPOSITORY);
            scene.offBoard(child);
        }
        scene.offBoard(new TrackerScene.Built(5));
        scene.projects.subIssuePages.put(
                "I_1 c1",
                new GitHubGraphQl.ListPage<>(
                        List.of(TrackerScene.ref(3), TrackerScene.ref(2)),
                        TrackerScene.END,
                        FakeGitHubProjects.COST));

        scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        final IssueRef parent = new IssueRef("porelo-ai/app#1");
        final org.fuin.porelo.issues.api.model.Issue read =
                scene.tracker
                        .read(new View.Issues(List.of(parent), Set.of()), Progress.NONE)
                        .issues()
                        .get(parent);
        assertThat(read.children())
                .as("every page, in GitHub's order")
                .containsExactly(
                        new IssueRef("porelo-ai/app#4"),
                        new IssueRef("porelo-ai/app#3"),
                        new IssueRef("porelo-ai/app#2"));
        assertThat(read.blockedBy()).containsExactly(new IssueRef("porelo-ai/app#5"));
        assertThat(scene.projects.calls("issueBoard"))
                .as("the story read by its id")
                .anySatisfy(
                        call ->
                                assertThat(String.valueOf(call.arguments().get(0)))
                                        .contains("I_1"));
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

    /** {@return the repositories' marks the board's cache file holds, as a new process reads it} */
    private Map<String, Cached.Repository> heldMarks() {
        return Caches.inFolder(copies.resolve("cache"), line -> {})
                .cache(new Caches.Key(TrackerScene.WEB, TrackerScene.ORG, 1, TrackerScene.TOKEN))
                .repositories();
    }

    /** {@return how many requests of a method the projects fake was asked} */
    private static int asked(final TrackerScene scene, final String method) {
        return scene.projects.calls(method).size();
    }

    @Test
    void aFirstFillReadsTheFieldsForTheProjectsIdAndAsksOneLook() {
        // Harm: every hard refresh spends a second quick check on what its lists already hold.
        final TrackerScene scene = scene();
        scene.quiet();

        scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        assertThat(asked(scene, "projectFields"))
                .as("the fields' read, which names the project's id")
                .isEqualTo(1);
        assertThat(asked(scene, "look")).as("one quick check").isEqualTo(1);
    }

    @Test
    void aReloadAsksOneLookAndNoFieldsWhenTheLookHoldsEveryField() {
        // Harm: a person's reload spends a fields' read and a second quick check on what one
        // quick check already answers.
        final TrackerScene scene = scene();
        scene.quiet();
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final int fields = asked(scene, "projectFields");
        final int looks = asked(scene, "look");

        final BoardContent board = scene.tracker.read(new View.Reload(), Progress.NONE);

        assertThat(asked(scene, "projectFields") - fields)
                .as("no fields' read: the look holds every field")
                .isZero();
        assertThat(asked(scene, "look") - looks).as("one quick check").isEqualTo(1);
        assertThat(scene.projects.calls("look").getLast().arguments().get(0))
                .as("the look names the project's id the cache holds")
                .isEqualTo(TrackerScene.PROJECT_ID);
        assertThat(board.issues().get(0).column())
                .as("the column, from the look's fields")
                .isEqualTo("Todo");
    }

    @Test
    void aReloadReadsTheFieldsWhenTheLookHoldsOnlyPartOfThem() {
        // Harm: a project of more fields than the look holds loses the rest at a reload, and a
        // value of one of them is no longer shown.
        final TrackerScene scene = scene();
        final List<GitHubGraphQl.ProjectField> all =
                scene.projects.projects.get(TrackerScene.ORG + "/1").fields();
        scene.projects.lookAnswers.clear();
        for (int look = 0; look < 64; look++) {
            scene.projects.lookAnswers.add(
                    () ->
                            new GitHubGraphQl.Look(
                                    TrackerScene.UPDATED,
                                    1,
                                    all.subList(0, 1),
                                    true,
                                    Map.of(),
                                    Map.of(),
                                    FakeGitHubProjects.COST,
                                    Instant.now()));
        }
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final int fields = asked(scene, "projectFields");
        final int looks = asked(scene, "look");

        final BoardContent board = scene.tracker.read(new View.Reload(), Progress.NONE);

        assertThat(asked(scene, "projectFields") - fields)
                .as("the fields' read, for those the look does not hold")
                .isEqualTo(1);
        assertThat(asked(scene, "look") - looks).as("one quick check").isEqualTo(1);
        assertThat(board.issues().get(0).column())
                .as("the column, from a field past the look's")
                .isEqualTo("Todo");
    }

    @Test
    void aReloadOfAProjectMadeAnewReadsItsNewIdAndLooksOnceMore() {
        // Harm: a project made anew under the same number can never be read again, since the
        // reload asks only the id the cache holds.
        final TrackerScene scene = scene();
        scene.quiet();
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        final GitHubGraphQl.ProjectFields old =
                scene.projects.projects.get(TrackerScene.ORG + "/1");
        scene.projects.projects.put(
                TrackerScene.ORG + "/1",
                new GitHubGraphQl.ProjectFields(
                        "PVT_2",
                        old.title(),
                        old.updatedAt(),
                        old.fields(),
                        old.pageInfo(),
                        old.cost()));
        scene.projects.readFailingOnce.put(
                "look",
                GitHubException.of(FailureKind.NOT_FOUND, "Could not resolve to a node", null));
        final int fields = asked(scene, "projectFields");
        final int looks = asked(scene, "look");

        final BoardContent board = scene.tracker.read(new View.Reload(), Progress.NONE);

        assertThat(asked(scene, "projectFields") - fields)
                .as("the fields' read, which names the new id")
                .isEqualTo(1);
        assertThat(asked(scene, "look") - looks)
                .as("the look GitHub finds no project for, and one with the new id")
                .isEqualTo(2);
        assertThat(scene.projects.calls("look").getLast().arguments().get(0))
                .as("the second look names the new id")
                .isEqualTo("PVT_2");
        assertThat(refs(board.issues()))
                .as("the board read anew")
                .containsExactly("porelo-ai/app#1", "porelo-ai/app#2");
    }

    @Test
    void aReloadWhoseLooksFindNoProjectFailsAfterTheSecondLook() {
        // Harm: a project GitHub shows no more by its id is asked for again and again.
        final TrackerScene scene = scene();
        scene.quiet();
        scene.tracker.read(new View.WholeBoard(), Progress.NONE);
        scene.projects.lookAnswers.clear();
        for (int look = 0; look < 64; look++) {
            scene.projects.lookAnswers.add(
                    () -> {
                        throw GitHubException.of(
                                FailureKind.NOT_FOUND, "Could not resolve to a node", null);
                    });
        }
        final int fields = asked(scene, "projectFields");
        final int looks = asked(scene, "look");

        assertThatThrownBy(() -> scene.tracker.read(new View.Reload(), Progress.NONE))
                .as("the reload fails")
                .isNotNull();
        assertThat(asked(scene, "projectFields") - fields)
                .as("one fields' read for the id")
                .isEqualTo(1);
        assertThat(asked(scene, "look") - looks)
                .as("the look of the id held and one of the id read, no more")
                .isEqualTo(2);
    }

    @Test
    void eachRepositorysMarkIsTheNewestTimeAndOpenCountOfItsList() {
        // Harm: a hard refresh asks a second quick check for what its lists already hold, or keeps
        // a mark that a pull request or a closed issue counts in, and every soft refresh after it
        // reads the repository again.
        final TrackerScene scene = scene();
        final Instant later = TrackerScene.UPDATED.plusSeconds(3_600);
        final List<Issue> listed = scene.rest.openIssues.get(TrackerScene.REPOSITORY);
        listed.add(rest(new TrackerScene.Built(3), 0, "closed", later, null));
        listed.add(
                rest(
                        new TrackerScene.Built(4),
                        0,
                        "open",
                        later.plusSeconds(3_600),
                        Models.of(IssuePullRequest.class)));

        scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        assertThat(heldMarks())
                .as("the list's newest issue time and its open issues, the pull request left out")
                .containsExactly(
                        Map.entry(
                                TrackerScene.REPOSITORY,
                                new Cached.Repository(
                                        TrackerScene.REPOSITORY, 2, later.toString())));
        assertThat(asked(scene, "look")).as("one quick check").isEqualTo(1);
    }

    @Test
    void aColdRefreshReadsItemsWithValuesOnly() {
        // Harm: every item page carries its issue's title, body, labels and links, which the
        // repositories' lists bring anyway, and the hard refresh of a large board takes more than
        // twice the cache design's time.
        final TrackerScene scene = new TrackerScene(copies);
        final TrackerScene.Built story = new TrackerScene.Built(1);
        story.children = List.of(TrackerScene.ref(2));
        story.blockedBy = List.of(TrackerScene.ref(3));
        scene.onBoard(story, TrackerScene.option("F_status", "Todo"));
        final TrackerScene.Built child = new TrackerScene.Built(2);
        child.parent = new GitHubGraphQl.IssueParent(story.id, 1, TrackerScene.REPOSITORY);
        scene.onBoard(child);
        scene.onBoard(new TrackerScene.Built(3));

        scene.tracker.read(new View.WholeBoard(), Progress.NONE);

        assertThat(scene.projects.calls("projectItems"))
                .as("no item page that carries its issue's parts")
                .isEmpty();
        assertThat(scene.projects.calls("projectItemValues"))
                .as("the items with their values alone")
                .isNotEmpty();
        final IssueRef parent = new IssueRef("porelo-ai/app#1");
        final org.fuin.porelo.issues.api.model.Issue read =
                scene.tracker
                        .read(new View.Issues(List.of(parent), Set.of()), Progress.NONE)
                        .issues()
                        .get(parent);
        assertThat(read.children())
                .as("the links read by id")
                .containsExactly(new IssueRef("porelo-ai/app#2"));
        assertThat(read.blockedBy()).containsExactly(new IssueRef("porelo-ai/app#3"));
    }

    @Test
    void aColdRefreshReadsTheListsBesideTheItems() {
        // Harm: the repositories' lists wait for the last item page, and the hard refresh takes the
        // items' time and the lists' time one after the other.
        final TrackerScene scene = new TrackerScene(copies);
        for (int number = 1; number <= 101; number++) {
            scene.onBoard(new TrackerScene.Built(number));
        }
        final java.util.concurrent.atomic.AtomicInteger pages =
                new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.atomic.AtomicBoolean listedDuringItems =
                new java.util.concurrent.atomic.AtomicBoolean();
        scene.projects.afterItemPage =
                () -> {
                    if (pages.incrementAndGet() < 2) {
                        return;
                    }
                    // The last item page waits a while for the list the first page's items named.
                    final long until =
                            System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
                    while (System.nanoTime() < until) {
                        synchronized (scene.rest.calls) {
                            if (scene.rest.calls.stream()
                                    .anyMatch(call -> call.method().equals("issues"))) {
                                listedDuringItems.set(true);
                                return;
                            }
                        }
                        Thread.onSpinWait();
                    }
                };

        // The fakes as they are, not taken in turn, so the list may run while an item page waits.
        final org.fuin.porelo.build.github.issues.IssueCall call =
                new org.fuin.porelo.build.github.issues.IssueCall(
                        TrackerScene.WEB,
                        TrackerScene.TOKEN,
                        scene.rest,
                        scene.projects,
                        Instant.now().plus(java.time.Duration.ofMinutes(5)));

        HardRefresh.run(
                call,
                new org.fuin.porelo.build.github.issues.Pace(),
                org.fuin.porelo.build.github.issues.References.project(TrackerScene.BOARD.value()),
                new Cache(Cached.State.empty(), java.time.Clock.systemUTC()),
                read -> {});

        assertThat(pages.get()).as("two item pages").isEqualTo(2);
        assertThat(listedDuringItems)
                .as("the repository's list begun before the last item page ended")
                .isTrue();
    }

    @Test
    void aReadBesideTheItemsThatFailsEndsTheItemRead() {
        // Harm: a list GitHub refuses for the rate leaves the item read going page after page,
        // sending requests GitHub already refuses and answering the failure only at its end.
        final TrackerScene scene = new TrackerScene(copies);
        for (int number = 1; number <= 201; number++) {
            scene.onBoard(new TrackerScene.Built(number));
        }
        scene.rest.failing.put(
                "issueFields",
                GitHubException.of(FailureKind.REFUSED, "refused by the fake", null));
        final java.util.concurrent.atomic.AtomicInteger pages =
                new java.util.concurrent.atomic.AtomicInteger();
        scene.projects.afterItemPage =
                () -> {
                    if (pages.incrementAndGet() > 1) {
                        return;
                    }
                    // The first page waits until the read beside it has failed.
                    final long until =
                            System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
                    while (System.nanoTime() < until) {
                        synchronized (scene.rest.calls) {
                            if (scene.rest.calls.stream()
                                    .anyMatch(call -> call.method().equals("issueFields"))) {
                                break;
                            }
                        }
                        Thread.onSpinWait();
                    }
                    try {
                        Thread.sleep(500);
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                };
        final org.fuin.porelo.build.github.issues.IssueCall call =
                new org.fuin.porelo.build.github.issues.IssueCall(
                        TrackerScene.WEB,
                        TrackerScene.TOKEN,
                        scene.rest,
                        scene.projects,
                        Instant.now().plus(java.time.Duration.ofMinutes(5)));

        assertThatThrownBy(
                        () ->
                                HardRefresh.run(
                                        call,
                                        new org.fuin.porelo.build.github.issues.Pace(),
                                        org.fuin.porelo.build.github.issues.References.project(
                                                TrackerScene.BOARD.value()),
                                        new Cache(
                                                Cached.State.empty(), java.time.Clock.systemUTC()),
                                        read -> {}))
                .as("the failure beside the items is answered");
        assertThat(pages.get()).as("no item page after the failure").isEqualTo(1);
    }
}
