package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.fuin.porelo.build.github.tracker.TrackerScene.ORG;
import static org.fuin.porelo.build.github.tracker.TrackerScene.REPOSITORY;
import static org.fuin.porelo.build.github.tracker.TrackerScene.TOKEN;
import static org.fuin.porelo.build.github.tracker.TrackerScene.WEB;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.IssueComment;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.model.Comment;
import org.fuin.porelo.issues.api.model.Field;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Schema;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.BoardContent;
import org.fuin.porelo.issues.api.view.Changes;
import org.fuin.porelo.issues.api.view.IssueSet;
import org.fuin.porelo.issues.api.view.Related;
import org.fuin.porelo.issues.api.view.UnlistedContent;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The views of a GitHub board: each answered whole, at the cost the issue text names, and a failed
 * read named by its case with GitHub's own words and never the token.
 */
class GitHubIssueTrackerTest {

    @TempDir Path copies;

    private static IssueRef ref(final int number) {
        return new IssueRef(REPOSITORY + "#" + number);
    }

    private static ScopeRef scope(final String repository) {
        return new ScopeRef(WEB + repository);
    }

    @Test
    void theWholeBoardIsAnsweredPastItsFirstPageWithItsValuesAndAToken() {
        // Harm: a board cut at its first page, which a caller takes as items gone.
        final TrackerScene scene = new TrackerScene(copies);
        for (int number = 1; number <= 150; number++) {
            scene.onBoard(
                    new Built(number),
                    TrackerScene.option("F_status", number % 2 == 0 ? "Done" : "Todo"),
                    TrackerScene.number("F_estimate", number));
        }
        final List<Integer> told = new ArrayList<>();

        final BoardContent board = scene.tracker.read(new View.WholeBoard(), told::add);

        assertThat(board.issues()).as("every item, past the first page").hasSize(150);
        final Issue first = board.issues().getFirst();
        assertThat(first.column()).as("the column from Status").isEqualTo("Todo");
        assertThat(first.onBoard()).as("an item of the board").isTrue();
        assertThat(first.fields())
                .as("the board's values by their kind, the column not among them")
                .containsEntry(
                        new FieldName("Estimate"),
                        new FieldValue.Number(new java.math.BigDecimal("1")))
                .doesNotContainKey(new FieldName("Status"));
        assertThat(board.token().value()).as("a token for the next question").isNotBlank();
        assertThat(told)
                .as("progress told, never falling, up to the whole")
                .isSorted()
                .contains(150);
    }

    @Test
    void theWholeBoardCostsItsItemPagesOnceAndNothingMoreFromItsCopy() {
        // Harm: every reload of a board spends the rate limit on a walk of all its items.
        final TrackerScene scene = new TrackerScene(copies);
        for (int number = 1; number <= 250; number++) {
            scene.onBoard(new Built(number), TrackerScene.option("F_status", "Todo"));
        }

        scene.tracker.read(new View.WholeBoard());
        final int cold = scene.requests();
        final int coldItems = scene.projects.reads("projectItems").size();
        final int coldFields = scene.projects.calls("projectFields").size();
        final int coldLooks = scene.projects.calls("look").size();
        final int coldItemLists = scene.rest.calls("projectItemsIfChanged").size();
        final int coldLists = scene.rest.calls("issuesIfChanged").size();
        scene.tracker.read(new View.WholeBoard());
        final int againItems = scene.projects.reads("projectItems").size() - coldItems;

        assertThat(coldItems).as("ceil(250 / 100) item pages").isEqualTo(3);
        assertThat(coldFields)
                .as("one read of the board's fields, the one its first page carries")
                .isEqualTo(1);
        assertThat(coldLooks)
                .as(
                        "two looks: the board's before its walk, its repositories' after their"
                                + " lists, so the next quiet poll costs one request")
                .isEqualTo(2);
        assertThat(coldItemLists)
                .as("one page of the board's REST item list beside the walk")
                .isEqualTo(1);
        assertThat(coldLists).as("the one repository's list").isEqualTo(1);
        assertThat(cold)
                .as(
                        "the item pages, the board's fields, its REST item list, the look and the"
                                + " repository's list, nothing else")
                .isEqualTo(coldItems + coldFields + coldItemLists + coldLooks + coldLists);
        assertThat(againItems).as("a read from the held copy walks no item page").isZero();
    }

    @Test
    void aRepositorysLabelsAreAnsweredWholeOneRequestPerHundred() {
        // Harm: a label list cut at its first page, so a caller creates a label that stands.
        final TrackerScene scene = new TrackerScene(copies);
        for (int at = 0; at < 120; at++) {
            scene.rest.labelsHeld.add(
                    Models.of(
                            org.fuin.porelo.forge.github.model.Label.class,
                            "name",
                            "label " + at,
                            "color",
                            "ededed"));
        }

        final List<org.fuin.porelo.issues.api.model.Label> labels =
                scene.tracker.read(new View.Labels(scope(REPOSITORY)));

        assertThat(labels).as("every label").hasSize(120);
        assertThat(labels.getLast().color()).as("its color kept").isEqualTo("ededed");
        assertThat(scene.rest.calls("labels")).as("one request per hundred").hasSize(2);
    }

    @Test
    void namedIssuesCostOneFieldReadAndOneReadPerHundredWhateverTheBoardHolds() {
        // Harm: the read of every change costs what the board holds and spends the rate limit.
        final TrackerScene scene = new TrackerScene(copies);
        final List<IssueRef> asked = new ArrayList<>();
        for (int number = 1; number <= 150; number++) {
            scene.onBoard(new Built(number), TrackerScene.option("F_status", "Todo"));
            asked.add(ref(number));
        }

        final IssueSet set = scene.tracker.read(new View.Issues(asked, Set.of()));

        assertThat(set.issues()).as("every issue named").hasSize(150);
        assertThat(scene.projects.reads("issueBoardByNumber"))
                .as("ceil(150 / 100) reads by number")
                .hasSize(2);
        assertThat(scene.projects.reads("projectFields")).as("the fields read once").hasSize(1);
        assertThat(scene.requests()).as("nothing else, no walk of the board").isEqualTo(3);
    }

    @Test
    void blockersAreReadToTheEndOneRoundAtATime() {
        // Harm: a rule judged on a blocker chain cut short frees an issue still waiting.
        final TrackerScene scene = new TrackerScene(copies);
        final Built one = new Built(1);
        one.blockedBy = List.of(TrackerScene.ref(2));
        final Built two = new Built(2);
        two.blockedBy = List.of(TrackerScene.ref(3));
        final Built three = new Built(3);
        three.blockedBy = List.of(TrackerScene.ref(1));
        scene.onBoard(one);
        scene.onBoard(two);
        scene.onBoard(three);

        final IssueSet set =
                scene.tracker.read(new View.Issues(List.of(ref(1)), Set.of(Related.BLOCKERS)));

        assertThat(set.issues().keySet())
                .as("the chain to its end, its loop read once")
                .containsExactlyInAnyOrder(ref(1), ref(2), ref(3));
        assertThat(scene.projects.reads("issueBoardByNumber"))
                .as("one read per round: the named, its blocker, that one's blocker")
                .hasSize(3);
        assertThat(scene.projects.reads("projectFields"))
                .as("the fields read once for every round")
                .hasSize(1);
    }

    @Test
    void siblingsAreReadThroughTheParentAndAnsweredBesideTheNamed() {
        // Harm: a story's state judged on part of its issues.
        final TrackerScene scene = new TrackerScene(copies);
        final Built parent = new Built(10);
        parent.children = List.of(TrackerScene.ref(11), TrackerScene.ref(12));
        final Built named = new Built(11);
        named.parent = new GitHubGraphQl.IssueParent("I_10", 10, REPOSITORY);
        final Built sibling = new Built(12);
        sibling.parent = named.parent;
        scene.onBoard(parent);
        scene.onBoard(named);
        scene.onBoard(sibling);

        final IssueSet set =
                scene.tracker.read(new View.Issues(List.of(ref(11)), Set.of(Related.SIBLINGS)));

        assertThat(set.issues().keySet())
                .as("the named, its parent and its sibling")
                .containsExactlyInAnyOrder(ref(10), ref(11), ref(12));
        assertThat(scene.projects.reads("issueBoardByNumber"))
                .as("the named, then the parent, then its other children")
                .hasSize(3);
    }

    @Test
    void anIssueGitHubDoesNotShowIsMissingAndTheOthersAreAnswered() {
        // Harm: one deleted or unseeable issue fails the read of every other one named with it.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));

        final IssueSet set =
                scene.tracker.read(new View.Issues(ref(1), ref(99), new IssueRef("PROJ-1")));

        assertThat(set.issue(ref(1))).as("the issue GitHub shows").isPresent();
        assertThat(set.missing())
                .as("the unknown number and the reference of no GitHub issue")
                .containsExactlyInAnyOrder(ref(99), new IssueRef("PROJ-1"));
    }

    @Test
    void theSchemaNamesTheColumnsTheFieldsAndTheRepositoriesOfTheBoard() {
        // Harm: a caller writes a column or field the board does not have, or makes issues in a
        // repository the board does not show.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        final Built elsewhere = new Built(2);
        elsewhere.repository = ORG + "/site";
        scene.onBoard(elsewhere);

        final Schema schema = scene.tracker.read(new View.BoardSchema());

        assertThat(schema.columns()).as("the options of Status").containsExactly("Todo", "Done");
        assertThat(schema.fields())
                .as("the other fields of known kinds, GitHub's own Title left out")
                .extracting(Field::name, Field::kind)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(
                                new FieldName("Estimate"), Field.Kind.NUMBER),
                        org.assertj.core.groups.Tuple.tuple(
                                new FieldName("Note"), Field.Kind.TEXT));
        assertThat(schema.scopes())
                .as("the repositories the board's issues are kept in")
                .containsExactly(scope(REPOSITORY), scope(ORG + "/site"));
        assertThat(schema.types()).as("the types the board uses").containsExactly("Task");
        assertThat(scene.projects.calls("projectFields"))
                .as("one read of the board's fields")
                .hasSize(1);
        assertThat(scene.rest.calls("projectItemsIfChanged"))
                .as("one page of the board's REST item list beside the walk")
                .hasSize(1);
        assertThat(scene.requests())
                .as(
                        "on a board not held yet, the item pages, its fields and its REST item"
                                + " list, nothing else")
                .isEqualTo(scene.projects.reads("projectItems").size() + 1 + 1);
    }

    private static final String LIBRARY = TrackerScene.ORG + "/lib";

    /** An item waiting on an issue of a repository the board holds no item of. */
    private static TrackerScene waitingOnALibrary(final Path copies) {
        final TrackerScene scene = new TrackerScene(copies);
        final Built one = new Built(1);
        one.blockedBy =
                List.of(
                        new org.fuin.porelo.forge.github.GitHubGraphQl.IssueRef(
                                "I_7", 7, 7, LIBRARY));
        scene.onBoard(one, TrackerScene.option("F_status", "Todo"));
        scene.openList(REPOSITORY);
        blocker(scene, "OPEN");
        return scene;
    }

    private static void blocker(final TrackerScene scene, final String state) {
        final Built seven = new Built(7);
        seven.repository = LIBRARY;
        seven.state = state;
        seven.title = state;
        scene.projects.byNumber.put(
                LIBRARY + "#7",
                new org.fuin.porelo.forge.github.GitHubGraphQl.IssueOnBoard(
                        seven.issue(), null, List.of(), TrackerScene.END, 0, false));
    }

    @Test
    void aBlockerOfAnItemThatNeverChangedIsFollowedFromTheWholeBoardOn() {
        // Harm: the issue an unchanged item waits on closes after the whole board was read, and
        // the item is shown blocked for good.
        final TrackerScene scene = waitingOnALibrary(copies);
        final Changes first =
                scene.tracker.read(
                        new View.ChangedSince(scene.tracker.read(new View.WholeBoard()).token()));
        blocker(scene, "CLOSED");

        final Changes next = scene.tracker.read(new View.ChangedSince(first.token()));

        assertThat(next.changed())
                .as("the blocker as it is now")
                .extracting(Issue::title)
                .contains("CLOSED");
    }

    @Test
    void aPollThatAnswersAnIssueReadsNoFieldsTheBoardsReadsHold() {
        // Harm: every poll that answers an issue spends requests on the board's fields again,
        // once for the model and once for each read by name.
        final TrackerScene scene = waitingOnALibrary(copies);
        final Changes first =
                scene.tracker.read(
                        new View.ChangedSince(scene.tracker.read(new View.WholeBoard()).token()));
        blocker(scene, "CLOSED");
        final int fieldsBefore = scene.projects.calls("projectFields").size();

        final Changes next = scene.tracker.read(new View.ChangedSince(first.token()));

        assertThat(next.changed())
                .as("the blocker as it is now")
                .extracting(Issue::title)
                .contains("CLOSED");
        assertThat(scene.projects.calls("projectFields").size() - fieldsBefore)
                .as(
                        "field reads of the poll: the board's own check of its time alone, none"
                                + " for the model or the read by name")
                .isEqualTo(1);
    }

    @Test
    void aBlockerGitHubShowsNoMoreIsGone() {
        // Harm: a deleted blocker kept by the caller for good, its item shown waiting on it.
        final TrackerScene scene = waitingOnALibrary(copies);
        final Changes first =
                scene.tracker.read(
                        new View.ChangedSince(scene.tracker.read(new View.WholeBoard()).token()));
        scene.projects.byNumber.remove(LIBRARY + "#7");

        final Changes next = scene.tracker.read(new View.ChangedSince(first.token()));

        assertThat(next.gone())
                .as("the blocker GitHub no longer shows")
                .contains(new org.fuin.porelo.issues.api.model.IssueRef(LIBRARY + "#7"));
    }

    @Test
    void theOpenIssuesOffTheBoardAreAnsweredWholeAndInTheWholeBoardAsNoItems() {
        // Harm: an open issue of the board's repositories that is no item is missing from the
        // planner's unlisted column, or is shown as an item of the board.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        scene.offBoard(new Built(5));
        scene.offBoard(new Built(6));

        final UnlistedContent unlisted = scene.tracker.read(new View.Unlisted());
        final BoardContent whole = scene.tracker.read(new View.WholeBoard());

        assertThat(unlisted.issues())
                .extracting(Issue::ref)
                .as("the open issues off the board")
                .containsExactlyInAnyOrder(ref(5), ref(6));
        assertThat(whole.issues())
                .filteredOn(issue -> !issue.onBoard())
                .extracting(Issue::ref)
                .as("the whole board covers them as no items")
                .containsExactlyInAnyOrder(ref(5), ref(6));
        assertThat(whole.issues())
                .filteredOn(Issue::onBoard)
                .extracting(Issue::ref)
                .as("the item stays the one item")
                .containsExactly(ref(1));
    }

    @Test
    void aRepositoryWhoseListFailsFailsAlone() {
        // Harm: one repository GitHub does not show fails every list, or hides the others' issues.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        final Built hidden = new Built(2);
        hidden.repository = ORG + "/hidden";
        scene.onBoard(hidden);
        scene.offBoard(new Built(5));
        scene.openList(ORG + "/hidden");
        final Built loose = new Built(8);
        loose.repository = ORG + "/hidden";
        scene.offBoard(loose);
        scene.hidden.add(ORG + "/hidden");

        final UnlistedContent read = scene.tracker.read(new View.Unlisted());

        assertThat(read.failed())
                .as("the repository GitHub does not show, alone")
                .containsOnlyKeys(scope(ORG + "/hidden"));
        assertThat(read.failed().get(scope(ORG + "/hidden")))
                .as("named as not found")
                .isInstanceOf(Failure.NotFound.class);
        assertThat(read.issues())
                .extracting(Issue::ref)
                .as("the other repository's issue still answered")
                .contains(ref(5));
    }

    @Test
    void anIssuesCommentsAreAnsweredWholeOldestFirstOneRequestPerHundred() {
        // Harm: a discussion cut at its first page.
        final TrackerScene scene = new TrackerScene(copies);
        for (int at = 0; at < 150; at++) {
            scene.rest.issueComments.add(
                    Models.of(
                            IssueComment.class,
                            "id",
                            100L + at,
                            "body",
                            "comment " + at,
                            "user",
                            Models.of(SimpleUser.class, "login", "alice"),
                            "createdAt",
                            OffsetDateTime.ofInstant(
                                    Instant.parse("2026-11-01T00:00:00Z").plusSeconds(at),
                                    ZoneOffset.UTC)));
        }

        final List<Comment> comments = scene.tracker.read(new View.Comments(ref(1)));

        assertThat(comments).as("every comment").hasSize(150);
        assertThat(comments.getFirst().text()).as("oldest first").isEqualTo("comment 0");
        assertThat(scene.rest.calls("issueComments")).as("one request per hundred").hasSize(2);
    }

    @Test
    void aRefusedTokenIsNamedWithGitHubsWordsAndNeverTheToken() {
        // Harm: the token in a message that ends in a log, or a refused token taken for a
        // missing board.
        final TrackerScene scene = new TrackerScene(copies);
        scene.projects.failing.put(
                "projectFields",
                GitHubException.of(
                        FailureKind.CREDENTIAL_REFUSED, "Bad credentials " + TOKEN, null));

        final TrackerException thrown =
                catchThrowableOfType(
                        TrackerException.class, () -> scene.tracker.read(new View.Issues(ref(1))));

        assertThat(thrown.failure()).as("the case").isInstanceOf(Failure.CredentialRefused.class);
        assertThat(thrown.getMessage())
                .as("GitHub's own words kept")
                .contains("Bad credentials")
                .doesNotContain(TOKEN);
    }

    @Test
    void aRateLimitIsNamedWithTheWaitGitHubAsked() {
        // Harm: a caller asks again at once and is refused again, or waits without end.
        final TrackerScene scene = new TrackerScene(copies);
        scene.projects.failing.put(
                "projectFields",
                GitHubException.of(
                        FailureKind.RATE_LIMITED,
                        "API rate limit exceeded",
                        Duration.ofSeconds(42)));

        final TrackerException thrown =
                catchThrowableOfType(
                        TrackerException.class, () -> scene.tracker.read(new View.Issues(ref(1))));

        assertThat(thrown.failure()).as("the case").isInstanceOf(Failure.RateLimited.class);
        assertThat(((Failure.RateLimited) thrown.failure()).retryAfter())
                .as("the wait GitHub named")
                .isEqualTo(Duration.ofSeconds(42));
        assertThat(thrown.getMessage()).as("GitHub's words").contains("API rate limit exceeded");
    }

    @Test
    void aBoardGitHubDoesNotShowIsNotFoundNamingTheBoard() {
        // Harm: a missing board taken for an empty one, and every item dropped by the caller.
        final TrackerScene scene = new TrackerScene(copies);
        scene.projects.projects.clear();

        final TrackerException thrown =
                catchThrowableOfType(
                        TrackerException.class, () -> scene.tracker.read(new View.WholeBoard()));

        assertThat(thrown.failure()).as("the case").isInstanceOf(Failure.NotFound.class);
        assertThat(((Failure.NotFound) thrown.failure()).what())
                .as("the board asked")
                .isEqualTo(TrackerScene.BOARD.value());
    }
}
