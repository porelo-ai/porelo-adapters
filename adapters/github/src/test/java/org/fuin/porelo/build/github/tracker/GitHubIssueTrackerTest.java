package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.fuin.porelo.build.github.tracker.TrackerScene.ORG;
import static org.fuin.porelo.build.github.tracker.TrackerScene.REPOSITORY;
import static org.fuin.porelo.build.github.tracker.TrackerScene.TOKEN;
import static org.fuin.porelo.build.github.tracker.TrackerScene.WEB;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.function.Supplier;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.IssueComment;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.command.Batch;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.model.Author;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.CommandId;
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
    void anIssueReadFromARepositoryIsAnsweredWithItsCreationTime() {
        // Harm: a caller cannot tell an issue it created from an older issue of the same title.
        final TrackerScene scene = new TrackerScene(copies);
        final Built item = new Built(1);
        item.created = Instant.parse("2026-10-02T06:07:08Z");
        scene.onBoard(item, TrackerScene.option("F_status", "Todo"));
        final Built off = new Built(2);
        off.created = Instant.parse("2026-10-03T09:10:11Z");
        scene.offBoard(off);

        final BoardContent board = scene.tracker.read(new View.WholeBoard());

        assertThat(board.issues())
                .as("each issue with the time GitHub made it")
                .extracting(Issue::ref, Issue::created)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(
                                ref(1), Instant.parse("2026-10-02T06:07:08Z")),
                        org.assertj.core.groups.Tuple.tuple(
                                ref(2), Instant.parse("2026-10-03T09:10:11Z")));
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
    void blockersAreAnsweredToTheEndOfTheirChain() {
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
        // Only a whole read fills the cache.
        scene.tracker.read(new View.WholeBoard());

        final IssueSet set =
                scene.tracker.read(new View.Issues(List.of(ref(1)), Set.of(Related.BLOCKERS)));

        assertThat(set.issues().keySet())
                .as("the chain to its end, its loop read once")
                .containsExactlyInAnyOrder(ref(1), ref(2), ref(3));
    }

    @Test
    void siblingsAreAnsweredWithTheirParentBesideTheNamed() {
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
        // Only a whole read fills the cache.
        scene.tracker.read(new View.WholeBoard());

        final IssueSet set =
                scene.tracker.read(new View.Issues(List.of(ref(11)), Set.of(Related.SIBLINGS)));

        assertThat(set.issues().keySet())
                .as("the named, its parent and its sibling")
                .containsExactlyInAnyOrder(ref(10), ref(11), ref(12));
    }

    @Test
    void anIssueGitHubDoesNotShowIsMissingAndTheOthersAreAnswered() {
        // Harm: one deleted or unseeable issue fails the read of every other one named with it.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        // Only a whole read fills the cache.
        scene.tracker.read(new View.WholeBoard());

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
        // Only a whole read fills the cache.
        scene.tracker.read(new View.WholeBoard());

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
    }

    /**
     * Harm: a caller sets the priority the schema names, and the write goes to the project's field
     * of that name, which cannot hold it.
     */
    @Test
    void theOrganizationsPriorityIsNotNamedBesideAProjectFieldOfThatNameOfAnyKind() {
        final TrackerScene scene = new TrackerScene(copies);
        scene.rest.issueFieldsHeld.add(IssueCases.priority());
        final GitHubGraphQl.ProjectFields held = scene.projects.projects.get(ORG + "/1");
        final List<GitHubGraphQl.ProjectField> fields = new ArrayList<>(held.fields());
        fields.add(new GitHubGraphQl.ProjectField("F_own", "Priority", "LABELS", List.of(), 5));
        scene.projects.projects.put(
                ORG + "/1",
                new GitHubGraphQl.ProjectFields(
                        held.id(),
                        held.title(),
                        held.updatedAt(),
                        fields,
                        held.pageInfo(),
                        held.cost()));
        scene.onBoard(new Built(1));
        scene.tracker.read(new View.WholeBoard());

        assertThat(scene.tracker.read(new View.BoardSchema()).priority()).isNull();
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
        seven.updated =
                "OPEN".equals(state) ? TrackerScene.UPDATED : TrackerScene.UPDATED.plusSeconds(60);
        final org.fuin.porelo.forge.github.GitHubGraphQl.IssueOnBoard on =
                new org.fuin.porelo.forge.github.GitHubGraphQl.IssueOnBoard(
                        seven.issue(), null, List.of(), TrackerScene.END, 0, false);
        scene.projects.byNumber.put(LIBRARY + "#7", on);
        scene.projects.onBoard.put(TrackerScene.PROJECT_ID + " I_7", on);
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
                .as("field reads of the poll: none, the quick check carries the fields")
                .isEqualTo(0);
    }

    @Test
    void aBlockerGitHubShowsNoMoreIsGone() {
        // Harm: a deleted blocker kept by the caller for good, its item shown waiting on it.
        final TrackerScene scene = waitingOnALibrary(copies);
        final Changes first =
                scene.tracker.read(
                        new View.ChangedSince(scene.tracker.read(new View.WholeBoard()).token()));
        scene.projects.byNumber.remove(LIBRARY + "#7");
        scene.projects.onBoard.remove(TrackerScene.PROJECT_ID + " I_7");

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

        final BoardContent whole = scene.tracker.read(new View.WholeBoard());
        final UnlistedContent unlisted = scene.tracker.read(new View.Unlisted());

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
        assertThat(scene.rest.deadlines)
                .as("every page read by the one limit of the call")
                .hasSize(1);
    }

    /**
     * Harm: a reader takes a comment of the organization's own people for a stranger's, or a
     * stranger's for theirs, and cannot open the comment where it was written.
     */
    @Test
    void aCommentCarriesItsAuthorsStandingAsGitHubSaysAndItsAddress() {
        final TrackerScene scene = new TrackerScene(copies);
        final String address = "https://github.com/acme/app/issues/1#issuecomment-";
        final Map<AuthorAssociation, Author.Standing> said = new LinkedHashMap<>();
        said.put(AuthorAssociation.OWNER, Author.Standing.OWNER);
        said.put(AuthorAssociation.MEMBER, Author.Standing.MEMBER);
        said.put(AuthorAssociation.COLLABORATOR, Author.Standing.COLLABORATOR);
        said.put(AuthorAssociation.CONTRIBUTOR, Author.Standing.CONTRIBUTOR);
        said.put(AuthorAssociation.FIRST_TIME_CONTRIBUTOR, Author.Standing.NONE);
        said.put(AuthorAssociation.NONE, Author.Standing.NONE);
        long id = 100;
        for (final AuthorAssociation association : said.keySet()) {
            scene.rest.issueComments.add(
                    Models.of(
                            IssueComment.class,
                            "id",
                            id,
                            "htmlUrl",
                            URI.create(address + id),
                            "body",
                            "seen",
                            "user",
                            Models.of(SimpleUser.class, "login", "alice"),
                            "authorAssociation",
                            association,
                            "createdAt",
                            OffsetDateTime.parse("2026-11-01T00:00:00Z")));
            id++;
        }

        final List<Comment> comments = scene.tracker.read(new View.Comments(ref(1)));

        assertThat(comments)
                .extracting(comment -> comment.author())
                .as("the standing GitHub gives, one by one")
                .containsExactlyElementsOf(
                        said.values().stream().map(each -> new Author("alice", each)).toList());
        assertThat(comments)
                .extracting(comment -> String.valueOf(comment.url()))
                .as("the address of each comment")
                .startsWith(address + 100, address + 101)
                .doesNotContain("null");
    }

    /** A call that holds the board at its look until it is let go. */
    private static final class Holding {

        private final CountDownLatch here = new CountDownLatch(1);

        private final CountDownLatch go = new CountDownLatch(1);

        private final FutureTask<Changes> call;

        Holding(final TrackerScene scene, final ChangeToken since) {
            final Supplier<GitHubGraphQl.Look> look = scene.projects.lookAnswers.poll();
            scene.projects.lookAnswers.addFirst(
                    () -> {
                        here.countDown();
                        try {
                            go.await();
                        } catch (final InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return look.get();
                    });
            call = new FutureTask<>(() -> scene.tracker.read(new View.ChangedSince(since)));
            Thread.ofPlatform().daemon().start(call);
        }

        /** Runs a call of the same board that waits for this one past its own time. */
        <T> FutureTask<T> letPass(final Callable<T> waiting, final Duration time) throws Exception {
            here.await();
            final FutureTask<T> second = new FutureTask<>(waiting);
            final Thread thread = Thread.ofPlatform().daemon().start(second);
            while (thread.getState() != Thread.State.BLOCKED) {
                assertThat(second.isDone()).as("the second call waits for the board").isFalse();
                Thread.onSpinWait();
            }
            final Instant over = Instant.now().plus(time);
            while (Instant.now().isBefore(over)) {
                Thread.sleep(5);
            }
            go.countDown();
            call.get();
            return second;
        }
    }

    @Test
    void aWriteWhoseTimePassedWhileItWaitedForTheBoardSendsNothing() throws Exception {
        // Harm: a write nobody waits for any more is written after its caller judged it lost and
        // wrote it again.
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        final ChangeToken since = scene.tracker.read(new View.WholeBoard()).token();
        final Duration time = Duration.ofMillis(50);
        final Batch batch =
                new Batch(
                        new BatchId("late"),
                        List.of(new Command.SetTitle(new CommandId("c1"), ref(1), "Late")));

        final BatchResult result =
                new Holding(scene, since)
                        .letPass(() -> scene.tracker.execute(batch, time), time)
                        .get();

        assertThat(scene.projects.calls)
                .as("no write went to GitHub")
                .noneMatch(each -> each.method().startsWith("changeIssues"));
        assertThat(result)
                .as("the batch answered not written, its time over")
                .isInstanceOfSatisfying(
                        BatchResult.NotWritten.class,
                        not -> assertThat(not.why()).isInstanceOf(Failure.Unreachable.class));
    }

    @Test
    void aReadWhoseTimePassedWhileItWaitedForTheBoardAsksNothing() throws Exception {
        // Harm: reads their callers gave up go on one after the other and hold the board.
        final Duration time = Duration.ofMillis(500);
        final TrackerScene scene = new TrackerScene(copies, time);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        final ChangeToken since = scene.tracker.read(new View.WholeBoard()).token();
        scene.projects.calls.clear();

        final FutureTask<Changes> second =
                new Holding(scene, since)
                        .letPass(() -> scene.tracker.read(new View.ChangedSince(since)), time);

        assertThat(
                        catchThrowableOfType(
                                        java.util.concurrent.ExecutionException.class, second::get)
                                .getCause())
                .as("the read answered unreachable, its time over")
                .isInstanceOfSatisfying(
                        TrackerException.class,
                        e -> assertThat(e.failure()).isInstanceOf(Failure.Unreachable.class));
        assertThat(scene.projects.calls("look")).as("only the first call looked").hasSize(1);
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
                        TrackerException.class, () -> scene.tracker.read(new View.WholeBoard()));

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
                        TrackerException.class, () -> scene.tracker.read(new View.WholeBoard()));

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
