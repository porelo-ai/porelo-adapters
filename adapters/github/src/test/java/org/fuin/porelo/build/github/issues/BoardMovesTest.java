package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.UPDATED;
import static org.fuin.porelo.build.github.issues.IssueFixtures.items;
import static org.fuin.porelo.build.github.issues.IssueFixtures.onBoard;
import static org.fuin.porelo.build.github.issues.IssueFixtures.option;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardOutcome;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssuePage;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BoardMovesTest {

    /** When GitHub's answer to a write says the board last changed: the write's own time. */
    private static final Instant WRITTEN = UPDATED.plusSeconds(30);

    private final IssueFixtures.Scene scene = new IssueFixtures.Scene().withBoard();

    /** A clock the pace's waits and GitHub's slow answers move on; the test never sleeps. */
    private static final class MovingClock extends Clock {

        private volatile Instant now = UPDATED;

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
            return now;
        }

        synchronized void pass(final Duration wait) {
            now = now.plus(wait);
        }
    }

    private final MovingClock clock = new MovingClock();

    /** The fake's calls one at a time, since the moves' mutations go side by side. */
    private final IssueCall call =
            new IssueCall(
                    IssueFixtures.WEB,
                    IssueFixtures.TOKEN,
                    scene.rest,
                    (GitHubProjects)
                            Proxy.newProxyInstance(
                                    GitHubProjects.class.getClassLoader(),
                                    new Class<?>[] {GitHubProjects.class},
                                    (proxy, method, args) -> {
                                        synchronized (scene.projects) {
                                            try {
                                                return method.invoke(scene.projects, args);
                                            } catch (final InvocationTargetException e) {
                                                throw e.getCause();
                                            }
                                        }
                                    }),
                    scene.call.deadline());

    private final Pace pace = new Pace(clock, LimitFactors.DEFAULT, clock::pass);

    private final BoardWrites writes =
            new BoardWrites(
                    pace,
                    (call, issue, board) -> {
                        throw new AssertionError("a move reads no issue by REST");
                    });

    private final References.Project project = References.project(BOARD);

    /** The board's fields as a copy kept them; read here, before the calls a test counts. */
    private final ProjectFieldsRead kept;

    BoardMovesTest() {
        kept = ProjectFieldsRead.read(scene.call, project, pace);
        scene.projects.calls.clear();
    }

    /** Lets the next mutations save every change and name the write's time. */
    private void saving(final int mutations) {
        for (int one = 0; one < mutations; one++) {
            scene.projects.readBackAnswers.add(
                    changes -> {
                        final List<Batch.Outcome<GitHubGraphQl.ProjectItem>> saved =
                                new ArrayList<>();
                        changes.forEach(change -> saved.add(Batch.Outcome.savedWithout()));
                        return new GitHubGraphQl.Written(
                                new Batch<>(saved, null, Duration.ofSeconds(1)), WRITTEN);
                    });
        }
    }

    private void shown(final int number, final String status) {
        scene.projects.byNumber.put(
                REPOSITORY + "#" + number,
                onBoard(
                        new IssueFixtures.Built("I_" + number, number).issue(),
                        List.of(option("F_status", status))));
    }

    /** Where the copies' files go, never the account's own cache. */
    @TempDir static Path files;

    /** The board as a look shows it: last changed at the time given, with three items. */
    private void looked(final Instant at) {
        scene.projects.lookAnswers.add(
                () ->
                        new GitHubGraphQl.Look(
                                at,
                                3,
                                List.of(),
                                false,
                                Map.of(),
                                Map.of(),
                                FakeGitHubProjects.COST,
                                null));
    }

    /**
     * Reads a board of three issues whole, lets {@code meanwhile} change it, moves issue 2 to Done
     * through the adapter's copies as GitHubIssues does, and polls with the first read's token.
     *
     * @param meanwhile What happens on GitHub between the read and the move.
     * @return The poll's pages; the calls before it are forgotten.
     */
    private List<IssuePage> movedThenPolled(final Runnable meanwhile) {
        final BoardChanges changes = new BoardChanges(pace);
        final BoardCopies copies =
                new BoardCopies(
                        pace, new BoardCopyFiles(files.resolve(UUID.randomUUID().toString())));
        final BoardReads reads = new BoardReads(pace, changes, copies);
        scene.projects.items.put(ORG + "/1", items(3));
        final String token = read(reads, null).getLast().changes();
        meanwhile.run();
        shown(2, "Todo");
        saving(1);
        changes.forget();
        final BoardCopies.Write write =
                copies.beforeWrite(call, changes.holder(call.token()), false);
        final BoardWrites.Written written =
                writes.written(
                        call, project, List.of(move(2, "Done")), copies.keptFields(write, project));
        changes.forget();
        copies.afterLaidWrite(
                call,
                write,
                project,
                written.laid(),
                written.placed(),
                written.unsure(),
                written.look(),
                written.before());
        scene.withBoardChangedAt(WRITTEN);
        changes.forget();
        scene.projects.calls.clear();
        return read(reads, token);
    }

    @Test
    void aPollAfterAMoveThroughTheAdapterIsOneLookAndNoItemPage() {
        // Harm: every poll after Porelo's own move asking GitHub what changed, item pages that
        // cost seconds and hold the person's board.
        final List<IssuePage> pages = movedThenPolled(() -> looked(UPDATED));

        assertThat(scene.projects.calls)
                .as("one look at the board, no item page, nothing read by name")
                .extracting(called -> called.method())
                .containsExactly("projectFields");
        assertThat(pages)
                .as("one page answered from the copy")
                .singleElement()
                .satisfies(
                        page -> {
                            assertThat(page.delta()).as("as a delta").isTrue();
                            assertThat(page.issues())
                                    .as("the moved issue alone, as written")
                                    .singleElement()
                                    .satisfies(
                                            issue ->
                                                    assertThat(issue.fields())
                                                            .as("its status after the move")
                                                            .containsEntry("Status", "Done"));
                        });
    }

    @Test
    void aSubIssueAWriteUnlinkedIsReadByNameAtTheNextPoll() {
        // Harm: the copy keeps a sub-issue under a parent it left, since the board's time does
        // not move for a link.
        final BoardChanges changes = new BoardChanges(pace);
        final BoardCopies copies =
                new BoardCopies(
                        pace, new BoardCopyFiles(files.resolve(UUID.randomUUID().toString())));
        final BoardReads reads = new BoardReads(pace, changes, copies);
        final IssueFixtures.Built parent = new IssueFixtures.Built("I_1", 1);
        parent.children = List.of(IssueFixtures.ref("I_3", 3));
        final IssueFixtures.Built child = new IssueFixtures.Built("I_3", 3);
        child.parent = new GitHubGraphQl.IssueParent("I_1", 1, REPOSITORY);
        scene.projects.items.put(
                ORG + "/1",
                List.of(
                        IssueFixtures.item(parent.issue(), List.of()),
                        items(3).get(1),
                        IssueFixtures.item(child.issue(), List.of())));
        final String token = read(reads, null).getLast().changes();
        parent.children = List.of();
        scene.projects.byNumber.put(REPOSITORY + "#1", onBoard(parent.issue(), List.of()));
        child.parent = null;
        scene.projects.byNumber.put(REPOSITORY + "#3", onBoard(child.issue(), List.of()));
        changes.forget();
        final BoardCopies.Write write =
                copies.beforeWrite(call, changes.holder(call.token()), false);
        final ProjectFieldsRead fields = Objects.requireNonNull(copies.keptFields(write, project));
        final List<BoardIssueReads.@Nullable Placed> placed =
                new BoardIssueReads(pace).readBack(call, fields, List.of(REPOSITORY + "#1"));
        copies.afterLaidWrite(
                call,
                write,
                project,
                List.of(REPOSITORY + "#1"),
                placed,
                List.of(),
                new ProjectFieldsRead(fields.projectId(), WRITTEN, fields.fields()),
                new BoardBefore(UPDATED, 3));
        scene.withBoardChangedAt(WRITTEN);
        changes.forget();
        scene.projects.calls.clear();

        final List<IssuePage> pages = read(reads, token);

        assertThat(pages.stream().flatMap(page -> page.issues().stream()).toList())
                .as("the sub-issue told without its old parent")
                .anySatisfy(
                        issue -> {
                            assertThat(issue.reference()).isEqualTo(REPOSITORY + "#3");
                            assertThat(issue.parent()).isNull();
                        });
    }

    @Test
    void aParentASubIssueLeftIsReadByNameAtTheNextPoll() {
        // Harm: the copy keeps a parent's sub-issue that left it, since the board's time does not
        // move for a link and only the sub-issue was written.
        final BoardChanges changes = new BoardChanges(pace);
        final BoardCopies copies =
                new BoardCopies(
                        pace, new BoardCopyFiles(files.resolve(UUID.randomUUID().toString())));
        final BoardReads reads = new BoardReads(pace, changes, copies);
        final IssueFixtures.Built parent = new IssueFixtures.Built("I_1", 1);
        parent.children = List.of(IssueFixtures.ref("I_3", 3));
        final IssueFixtures.Built child = new IssueFixtures.Built("I_3", 3);
        child.parent = new GitHubGraphQl.IssueParent("I_1", 1, REPOSITORY);
        scene.projects.items.put(
                ORG + "/1",
                List.of(
                        IssueFixtures.item(parent.issue(), List.of()),
                        items(3).get(1),
                        IssueFixtures.item(child.issue(), List.of())));
        final String token = read(reads, null).getLast().changes();
        parent.children = List.of();
        scene.projects.byNumber.put(REPOSITORY + "#1", onBoard(parent.issue(), List.of()));
        child.parent = null;
        scene.projects.byNumber.put(REPOSITORY + "#3", onBoard(child.issue(), List.of()));
        changes.forget();
        final BoardCopies.Write write =
                copies.beforeWrite(call, changes.holder(call.token()), false);
        final ProjectFieldsRead fields = Objects.requireNonNull(copies.keptFields(write, project));
        final List<BoardIssueReads.@Nullable Placed> placed =
                new BoardIssueReads(pace).readBack(call, fields, List.of(REPOSITORY + "#3"));
        copies.afterLaidWrite(
                call,
                write,
                project,
                List.of(REPOSITORY + "#3"),
                placed,
                List.of(),
                new ProjectFieldsRead(fields.projectId(), WRITTEN, fields.fields()),
                new BoardBefore(UPDATED, 3));
        scene.withBoardChangedAt(WRITTEN);
        changes.forget();
        scene.projects.calls.clear();

        final List<IssuePage> pages = read(reads, token);

        assertThat(pages.stream().flatMap(page -> page.issues().stream()).toList())
                .as("the old parent told without the sub-issue")
                .anySatisfy(
                        issue -> {
                            assertThat(issue.reference()).isEqualTo(REPOSITORY + "#1");
                            assertThat(issue.children()).isEmpty();
                        });
    }

    @Test
    void anOptionTheKeptFieldsLackIsSentAfterAFreshReadOfTheFieldsNeverRefusedUnasked() {
        // Harm: a move refused for an option the board gained since the copy was kept, a refusal
        // GitHub never gave.
        final ProjectFieldsRead.Field status = Objects.requireNonNull(kept.field("Status"));
        final Map<String, ProjectFieldsRead.Field> older = new java.util.LinkedHashMap<>();
        older.putAll(kept.fields());
        older.put(
                "Status",
                new ProjectFieldsRead.Field(
                        status.id(), status.databaseId(), status.dataType(), Map.of()));
        final ProjectFieldsRead stale =
                new ProjectFieldsRead(kept.projectId(), kept.updatedAt(), older);
        shown(7, "Todo");
        saving(1);

        final BoardWrites.Written written =
                writes.written(call, project, List.of(move(7, "Done")), stale);

        assertThat(written.outcomes())
                .as("the move is done on the fields as GitHub holds them now")
                .extracting(BoardOutcome::outcome)
                .containsExactly(BoardOutcome.Outcome.DONE);
        assertThat(scene.projects.calls("projectFields"))
                .as("the fields read once more, fresh")
                .hasSize(1);
        assertThat(scene.projects.calls("changeIssuesReadBack"))
                .as("the move sent once, with the option's id")
                .hasSize(1);
    }

    @Test
    void anOptionGitHubAlsoLacksIsRefusedWithOneFreshReadAndNothingSent() {
        // Harm: a refusal retried for ever, or sent on to GitHub for an option it does not hold.
        shown(7, "Todo");

        final BoardWrites.Written written =
                writes.written(call, project, List.of(move(7, "Nope")), kept);

        assertThat(written.outcomes())
                .as("refused, naming the field")
                .containsExactly(
                        new BoardOutcome(
                                REPOSITORY + "#7", BoardOutcome.Outcome.REFUSED, "Status"));
        assertThat(scene.projects.calls("changeIssuesReadBack")).as("nothing sent").isEmpty();
    }

    @Test
    void aNumberIsLaidAsGitHubShowsIt() {
        // Harm: the copy shows a number as the caller wrote it, which no read of GitHub shows,
        // until the issue changes again.
        shown(7, "Todo");
        saving(1);

        final BoardWrites.Written written =
                writes.written(
                        call,
                        project,
                        List.of(
                                new BoardChange(
                                        REPOSITORY + "#7",
                                        BoardChange.Place.KEEP,
                                        Map.of("Estimate", "3.0"))),
                        kept);

        assertThat(written.placed())
                .as("the issue laid")
                .singleElement()
                .satisfies(
                        one ->
                                assertThat(one.issue().fields())
                                        .as("the number as a read of GitHub shows it")
                                        .containsEntry("Estimate", "3"));
    }

    @Test
    void aChangeBySomeoneElseBeforeAMoveIsToldByTheNextPoll() {
        // Harm: a card someone else moved just before Porelo's own move hidden behind the move's
        // time, so the planner's board stays silently wrong.
        final Instant foreign = UPDATED.plusSeconds(10);
        final List<IssuePage> pages =
                movedThenPolled(
                        () -> {
                            scene.projects.items.put(
                                    ORG + "/1",
                                    List.of(
                                            IssueFixtures.item(
                                                    new IssueFixtures.Built("I_1", 1).issue(),
                                                    List.of(
                                                            new GitHubGraphQl.ItemValue(
                                                                    "F_status",
                                                                    "O_done",
                                                                    "Done",
                                                                    null,
                                                                    null,
                                                                    foreign))),
                                            items(3).get(1),
                                            items(3).get(2)));
                            looked(foreign);
                        });

        assertThat(pages.stream().flatMap(page -> page.issues().stream()).toList())
                .as("the issue someone else moved is told, as GitHub holds it now")
                .anySatisfy(
                        issue -> {
                            assertThat(issue.reference()).isEqualTo(REPOSITORY + "#1");
                            assertThat(issue.fields()).containsEntry("Status", "Done");
                        });
    }

    private List<IssuePage> read(final BoardReads reads, final @Nullable String since) {
        final List<IssuePage> pages = new ArrayList<>();
        IssuePage page = reads.page(call, BOARD, BoardSide.BOARD, null, null, since);
        pages.add(page);
        while (page.cursor() != null) {
            page = reads.page(call, BOARD, BoardSide.BOARD, null, page.cursor(), null);
            pages.add(page);
        }
        return pages;
    }

    private static BoardChange move(final int number, final String status) {
        return new BoardChange(
                REPOSITORY + "#" + number, BoardChange.Place.KEEP, Map.of("Status", status));
    }

    @Test
    void aMoveReadsItsIssueByNameAndSendsOneMutationOnTheKeptFields() {
        // Harm: a move that reads the board's fields, the issue by REST and itself back holds the
        // person's board for seconds; one the copy is not told of is shown wrong.
        shown(7, "Todo");
        saving(1);

        final BoardWrites.Written written =
                writes.written(call, project, List.of(move(7, "Done")), kept);

        assertThat(written.outcomes())
                .as("the move is done")
                .containsExactly(
                        new BoardOutcome(REPOSITORY + "#7", BoardOutcome.Outcome.DONE, null));
        assertThat(scene.projects.calls)
                .as(
                        "one read by name with a look beside it and one mutation reading its"
                                + " items back; no field read")
                .extracting(called -> called.method())
                .containsExactlyInAnyOrder("look", "issueBoardByNumber", "changeIssuesReadBack");
        assertThat(scene.rest.calls)
                .as("no REST request: the issue's node id and item come from the read by name")
                .isEmpty();
        assertThat(written.placed())
                .as("the issue is laid with the status the write saved, no read back")
                .singleElement()
                .satisfies(
                        one ->
                                assertThat(one.issue().fields())
                                        .as("its status after the write")
                                        .containsEntry("Status", "Done"));
        assertThat(written.unsure()).as("nothing is left to read by name").isEmpty();
        assertThat(written.look())
                .as("the copy keeps the board's time the write's answer named")
                .extracting(ProjectFieldsRead::updatedAt)
                .isEqualTo(WRITTEN);
    }

    @Test
    void fortyMovesAreOneReadAndEightMutationsOfFiveSentSideBySide() {
        // Harm: forty moves sent one after the other take longer than the planner waits, and are
        // cut off half saved.
        final List<BoardChange> changes = new ArrayList<>();
        for (int number = 1; number <= 40; number++) {
            shown(number, "Todo");
            changes.add(move(number, "Done"));
        }
        saving(8);

        final BoardWrites.Written written = writes.written(call, project, changes, kept);

        assertThat(written.outcomes())
                .as("every move is done")
                .extracting(BoardOutcome::outcome)
                .containsOnly(BoardOutcome.Outcome.DONE)
                .hasSize(40);
        assertThat(scene.projects.calls("issueBoardByNumber"))
                .as("the forty issues are read by name at once")
                .hasSize(1);
        assertThat(scene.projects.calls("changeIssuesReadBack"))
                .as("eight mutations of five changes, each one request's weight at most")
                .extracting(called -> ((List<?>) called.arguments().get(1)).size())
                .containsOnly(SideBySideChanges.MOST_READ_BACK_CHANGES)
                .hasSize(8);
        assertThat(written.laid()).as("all forty laid on the copy").hasSize(40);
    }

    @Test
    void aValueTheIssueAlreadyHoldsIsNotSentAgain() {
        // Harm: a move sent for an issue already in its column costs a mutation for nothing.
        shown(7, "Done");

        final BoardWrites.Written written =
                writes.written(call, project, List.of(move(7, "Done")), kept);

        assertThat(written.outcomes())
                .as("the move is done")
                .extracting(BoardOutcome::outcome)
                .containsExactly(BoardOutcome.Outcome.DONE);
        assertThat(scene.projects.calls("changeIssuesReadBack")).as("no mutation").isEmpty();
        assertThat(written.look()).as("nor a read of the board's time").isNull();
    }

    @Test
    void aMutationCutOnTheLineIsUnknownAndItsIssueIsReadByNameBeforeTheCopyAnswersIt() {
        // Harm: a write cut on the line answered as not written may stand all the same; the
        // planner then writes it twice or the copy shows the board wrong.
        shown(7, "Todo");
        scene.projects.failingOnce.put(
                "changeIssuesReadBack",
                GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "connection reset", null));

        final BoardWrites.Written written =
                writes.written(call, project, List.of(move(7, "Done")), kept);

        assertThat(written.outcomes())
                .as("the move's outcome is unknown, never refused or done")
                .extracting(BoardOutcome::outcome)
                .containsExactly(BoardOutcome.Outcome.UNKNOWN);
        assertThat(written.laid()).as("nothing laid from a guess").isEmpty();
        assertThat(written.unsure())
                .as("the issue is read by name before the copy answers it")
                .containsExactly(REPOSITORY + "#7");
    }

    @Test
    void aRateLimitBeforeAnythingStandsFailsTheWholeCall() {
        // Harm: a move refused for the rate answered as done is lost; answered per change, the
        // planner would not know to wait.
        shown(7, "Todo");
        scene.projects.failingOnce.put(
                "changeIssuesReadBack",
                GitHubException.of(FailureKind.RATE_LIMITED, "API rate limit exceeded", null));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> writes.written(call, project, List.of(move(7, "Done")), kept));

        assertThat(refused).as("the call fails as a whole").isNotNull();
        assertThat(refused.reason())
                .as("for the rate limit, so the planner waits and sends it again")
                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
    }

    @Test
    void withoutAKeptCopyTheFieldsAreReadOnceMore() {
        // Harm: a move on a board no copy holds has no field ids to send; it must not fail.
        shown(7, "Todo");
        saving(1);

        writes.written(call, project, List.of(move(7, "Done")), null);

        assertThat(scene.projects.calls)
                .as("the fields, the issue by name, one mutation")
                .extracting(called -> called.method())
                .containsExactly("projectFields", "issueBoardByNumber", "changeIssuesReadBack");
        assertThat(scene.projects.calls("changeIssuesReadBack").getFirst().arguments().get(1))
                .as("the value sent by the field's and option's ids")
                .isEqualTo(
                        List.of(
                                new GitHubGraphQl.ItemChange.Value(
                                        GitHubGraphQl.FieldValue.option(
                                                "ITEM_I_7", "F_status", "O_done"))));
    }
}
