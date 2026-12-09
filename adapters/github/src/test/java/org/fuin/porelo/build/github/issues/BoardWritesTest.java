package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GraphQlCost;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.forge.github.model.IssueFieldOptionsInner;
import org.fuin.porelo.forge.github.model.IssueFieldValue;
import org.fuin.porelo.forge.github.model.IssuePullRequest;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequest;
import org.fuin.porelo.forge.github.model.IssuesUpdateRequestIssueFieldValuesInner;
import org.fuin.porelo.issues.api.BoardChange;
import org.fuin.porelo.issues.api.BoardOutcome;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueChanges;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class BoardWritesTest {

    private static final String WEB = "https://github.com/";

    private static final String TOKEN = "lent-for-this-call";

    private static final String REFERENCE = "acme/app#7";

    private static final References.Issue ISSUE = References.issue(REFERENCE);

    private static final References.Project PROJECT =
            References.project("https://github.com/orgs/acme/projects/1");

    private static final Instant WHEN = Instant.parse("2026-01-01T00:00:00Z");

    /** A clock the pace's waits move on, so a test neither sleeps nor depends on the hour. */
    private static final class MovingClock extends Clock {

        private Instant now = WHEN;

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

        void pass(final Duration wait) {
            now = now.plus(wait);
        }
    }

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final FakeGitHubProjects projects = new FakeGitHubProjects(rest.guard);

    private final IssueCall call = new IssueCall(WEB, TOKEN, rest, projects, WHEN.plusSeconds(60));

    /** The issue each read answers in turn; the last stays. */
    private final Deque<TrackerIssue> reads = new ArrayDeque<>();

    private final MovingClock clock = new MovingClock();

    private final BoardWrites writes =
            new BoardWrites(
                    new Pace(clock, LimitFactors.DEFAULT, clock::pass),
                    (call, issue, board) ->
                            reads.size() > 1 ? reads.removeFirst() : reads.getFirst());

    @Test
    void anEditOfTitleStateNotPlannedAndAFieldWritesEachAndAnswersTheIssueReadBack() {
        reads.add(tracked("v1", List.of(), null));
        reads.add(tracked("v2", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        rest.issueFieldsHeld.add(priority());

        final TrackerIssue answered =
                writes.edit(
                        call,
                        ISSUE,
                        new IssueChanges(
                                "New title",
                                null,
                                "not planned",
                                null,
                                null,
                                null,
                                Map.of("Priority", "High"),
                                null,
                                null,
                                null),
                        "v1");

        assertThat(rest.calls("updateIssue"))
                .as("the issue's own members go in one update")
                .hasSize(1);
        final IssuesUpdateRequest update =
                (IssuesUpdateRequest) rest.calls("updateIssue").getFirst().arguments().get(1);
        assertThat(update.title()).as("the title given").isEqualTo("New title");
        assertThat(update.state()).as("the state moves by GraphQL, not by the update").isNull();
        assertThat(update.issueFieldValues())
                .as("the issue field set by its id to the option's name")
                .singleElement()
                .satisfies(
                        value -> {
                            assertThat(value.fieldId()).as("Priority's id").isEqualTo(31L);
                            assertThat(value.value()).as("the option given").isEqualTo("High");
                        });
        assertThat(projects.calls("closeIssues"))
                .as("the issue is closed once, as not planned")
                .singleElement()
                .extracting(called -> called.arguments().getFirst())
                .isEqualTo(
                        List.of(
                                new GitHubGraphQl.IssueClose(
                                        "I_7", GitHubGraphQl.StateReason.NOT_PLANNED)));
        assertThat(answered.version())
                .as("the issue as read back after the writes")
                .isEqualTo("v2");
    }

    @Test
    void anEditAtAStaleVersionIsAConflictAndWritesNothing() {
        reads.add(tracked("v2", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.edit(
                                        call,
                                        ISSUE,
                                        new IssueChanges(
                                                "New title",
                                                null,
                                                "completed",
                                                null,
                                                null,
                                                null,
                                                null,
                                                null,
                                                null,
                                                null),
                                        "v1"));

        assertThat(refused.reason())
                .as("the issue changed since v1")
                .isEqualTo(ForgeIssuesRefused.Reason.CONFLICT);
        assertThat(refused.version()).as("the version it has now").isEqualTo("v2");
        assertThat(rest.calls).as("nothing is asked of REST, let alone written").isEmpty();
        assertThat(projects.calls).as("nothing is written by GraphQL").isEmpty();
    }

    @Test
    void anOptionTheIssueFieldLacksIsRefusedAndNothingIsWritten() {
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        rest.issueFieldsHeld.add(priority());

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.edit(
                                        call,
                                        ISSUE,
                                        new IssueChanges(
                                                "New title",
                                                null,
                                                "completed",
                                                null,
                                                null,
                                                null,
                                                Map.of("Priority", "Urgent"),
                                                null,
                                                null,
                                                null),
                                        "v1"));

        assertThat(refused.reason())
                .as("an option GitHub cannot hold")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the field whose option is missing").isEqualTo("Priority");
        assertThat(rest.calls("updateIssue")).as("the title is not written either").isEmpty();
        assertThat(projects.calls).as("the state is not written either").isEmpty();
    }

    @Test
    void theChildrenGivenReplaceTheIssuesSubIssuesWholeInTheirOrder() {
        reads.add(tracked("v1", List.of("acme/app#2", "acme/app#3"), null));
        shown(REFERENCE, 1007L, "I_7");
        shown("acme/app#2", 1002L, "I_2");
        shown("acme/app#3", 1003L, "I_3");
        shown("acme/app#4", 1004L, "I_4");

        writes.edit(
                call,
                ISSUE,
                new IssueChanges(
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        List.of("acme/app#4", "acme/app#2"),
                        null),
                "v1");

        assertThat(rest.calls("removeSubIssue"))
                .as("the sub-issue not given is taken off")
                .singleElement()
                .extracting(FakeGitHub.Call::arguments)
                .isEqualTo(List.of(7L, 1003L));
        assertThat(rest.calls("addSubIssue"))
                .as("the sub-issue given and missing is added")
                .singleElement()
                .extracting(FakeGitHub.Call::arguments)
                .isEqualTo(List.of(7L, 1004L, true));
        assertThat(rest.calls("reprioritizeSubIssue"))
                .as("the new one, appended by GitHub, is moved before the kept one")
                .singleElement()
                .extracting(FakeGitHub.Call::arguments)
                .isEqualTo(java.util.Arrays.asList(7L, 1004L, null, 1002L));
    }

    @Test
    void aBoardWriteAnswersEachChangeInOrderAndGoesOnPastOneThatFails() {
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "I_1");
        shown("acme/app#3", 1003L, "I_3");
        projects.onBoard.put("I_3", onBoard("I_3", "item-3"));

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(
                                new BoardChange(
                                        "acme/app#1",
                                        BoardChange.Place.ADD,
                                        Map.of("Status", "Todo")),
                                new BoardChange(
                                        "acme/app#2",
                                        BoardChange.Place.KEEP,
                                        Map.of("Status", "Nope")),
                                new BoardChange("acme/app#99", BoardChange.Place.ADD, Map.of()),
                                new BoardChange(
                                        "acme/app#3",
                                        BoardChange.Place.KEEP,
                                        Map.of("Size", "3"))));

        assertThat(outcomes)
                .as("one outcome per change, in their order; the failures stop none after them")
                .containsExactly(
                        new BoardOutcome("acme/app#1", BoardOutcome.Outcome.DONE, null),
                        new BoardOutcome("acme/app#2", BoardOutcome.Outcome.REFUSED, "Status"),
                        new BoardOutcome("acme/app#99", BoardOutcome.Outcome.NO_SUCH_ISSUE, null),
                        new BoardOutcome("acme/app#3", BoardOutcome.Outcome.DONE, null));
        assertThat(projects.calls("projectFields"))
                .as("the project's fields are read once")
                .hasSize(1);
        assertThat(projects.calls("setFieldValues"))
                .as("the fields of the two changes made, each set on its own item")
                .extracting(called -> called.arguments().get(1))
                .containsExactly(
                        List.of(
                                GitHubGraphQl.FieldValue.option(
                                        "PVTI_I_1", "F_status", "opt-todo")),
                        List.of(GitHubGraphQl.FieldValue.number("item-3", "F_size", 3.0)));
    }

    @Test
    void anIssueNamedTwiceIsWrittenWhollyInItsOrderSoTheLaterChangeStands() {
        // Harm: the later change of an issue sent first and overwritten by the earlier one, so
        // the board holds what the planner replaced while both are answered Done.
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "I_1");
        projects.onBoard.put("I_1", onBoard("I_1", "PVTI_I_1"));

        final BoardWrites.Written written =
                writes.written(
                        call,
                        PROJECT,
                        List.of(
                                new BoardChange(
                                        "acme/app#1",
                                        BoardChange.Place.ADD,
                                        Map.of("Status", "Todo")),
                                new BoardChange(
                                        "acme/app#1",
                                        BoardChange.Place.KEEP,
                                        Map.of("Status", "Done"))),
                        null);

        assertThat(projects.calls("setFieldValues"))
                .as("both changes sent one after the other, the later one last")
                .extracting(called -> called.arguments().get(1))
                .containsExactly(
                        List.of(
                                GitHubGraphQl.FieldValue.option(
                                        "PVTI_I_1", "F_status", "opt-todo")),
                        List.of(
                                GitHubGraphQl.FieldValue.option(
                                        "PVTI_I_1", "F_status", "opt-done")));
        assertThat(projects.calls("changeIssuesReadBack"))
                .as("no part of the issue sent beside the others")
                .isEmpty();
        assertThat(written.unsure())
                .as("the issue read by name before the copy answers it")
                .containsExactly("acme/app#1");
    }

    @Test
    void movesSavedBeforeALaterChangeFailsWholeAreAnsweredAsTheyStand() {
        // Harm: moves that stand on the board answered as a failed call, so the planner believes
        // nothing was written.
        projects.fieldPages.add(board());
        projects.byNumber.put(
                "acme/app#3",
                IssueFixtures.onBoard(
                        new IssueFixtures.Built("I_3", 3).issue(),
                        List.of(IssueFixtures.option("F_status", "Todo"))));
        projects.readBackAnswers.add(
                changes ->
                        new GitHubGraphQl.Written(
                                new Batch<>(
                                        changes.stream()
                                                .map(
                                                        change ->
                                                                Batch.Outcome
                                                                        .<GitHubGraphQl.ProjectItem>
                                                                                savedWithout())
                                                .toList(),
                                        null,
                                        Duration.ofSeconds(1)),
                                WHEN));
        shown("acme/app#1", 1001L, "I_1");
        rest.failingOnce.put(
                "issue",
                GitHubException.of(FailureKind.RATE_LIMITED, "API rate limit exceeded", null));

        final BoardWrites.Written written =
                writes.written(
                        call,
                        PROJECT,
                        List.of(
                                new BoardChange(
                                        "acme/app#3",
                                        BoardChange.Place.KEEP,
                                        Map.of("Status", "Done")),
                                new BoardChange(
                                        "acme/app#1",
                                        BoardChange.Place.ADD,
                                        Map.of("Status", "Todo"))),
                        null);

        assertThat(written.outcomes())
                .as("the move as it stands, the change that failed as unknown")
                .containsExactly(
                        new BoardOutcome("acme/app#3", BoardOutcome.Outcome.DONE, null),
                        new BoardOutcome("acme/app#1", BoardOutcome.Outcome.UNKNOWN, null));
        assertThat(written.unsure())
                .as("the change that failed read by name before the copy answers it")
                .contains("acme/app#1");
    }

    @Test
    void aBoardWriteSentWithoutAnAnswerIsUnknownAndNotSentAgain() {
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "I_1");
        shown("acme/app#3", 1003L, "I_3");
        projects.onBoard.put("I_1", onBoard("I_1", "item-1"));
        projects.onBoard.put("I_3", onBoard("I_3", "item-3"));
        projects.failingOnce.put(
                "setFieldValues",
                GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "no answer", null));

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(
                                new BoardChange(
                                        "acme/app#1", BoardChange.Place.KEEP, Map.of("Size", "5")),
                                new BoardChange(
                                        "acme/app#3",
                                        BoardChange.Place.KEEP,
                                        Map.of("Size", "8"))));

        assertThat(outcomes)
                .as("the first is unknown, the next is made")
                .containsExactly(
                        new BoardOutcome("acme/app#1", BoardOutcome.Outcome.UNKNOWN, null),
                        new BoardOutcome("acme/app#3", BoardOutcome.Outcome.DONE, null));
        assertThat(projects.calls("setFieldValues"))
                .as("each change's values are sent once, the unanswered one never again")
                .extracting(called -> called.arguments().get(1))
                .containsExactly(
                        List.of(GitHubGraphQl.FieldValue.number("item-1", "F_size", 5.0)),
                        List.of(GitHubGraphQl.FieldValue.number("item-3", "F_size", 8.0)));
    }

    @Test
    void anEditSentWithoutAnAnswerIsWriteOutcomeUnknownAndNotSentAgain() {
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        rest.failingOnce.put(
                "updateIssue",
                GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "no answer", null));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.edit(
                                        call,
                                        ISSUE,
                                        new IssueChanges(
                                                "New title",
                                                null,
                                                "completed",
                                                null,
                                                null,
                                                null,
                                                null,
                                                null,
                                                null,
                                                null),
                                        "v1"));

        assertThat(refused.reason())
                .as("no answer says whether the update was made")
                .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        assertThat(rest.calls("updateIssue")).as("the update is sent once").hasSize(1);
        assertThat(projects.calls("closeIssues"))
                .as("no write follows one of unknown outcome")
                .isEmpty();
    }

    @Test
    void aBlankTitleIsRefusedBeforeAnyWrite() {
        // Harm: the state written before GitHub refuses the title, leaving half an edit.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");

        final ForgeIssuesRefused refused =
                refusedEdit(
                        new IssueChanges(
                                "  ", null, "completed", null, null, null, null, null, null, null));

        assertRefused(refused, "title");
        assertNothingWritten();
    }

    @Test
    void aRepeatedChildIsRefusedBeforeAnyWrite() {
        // Harm: a sub-issue added twice, or the reordering failing after the title was written.
        reads.add(tracked("v1", List.of("acme/app#2"), null));
        shown(REFERENCE, 1007L, "I_7");
        shown("acme/app#2", 1002L, "I_2");

        final ForgeIssuesRefused refused =
                refusedEdit(
                        new IssueChanges(
                                "New title",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                List.of("acme/app#2", "acme/app#2"),
                                null));

        assertRefused(refused, "children");
        assertNothingWritten();
    }

    @Test
    void aRepeatedBlockerIsRefusedBeforeAnyWrite() {
        // Harm: the same dependency sent twice, the second refused after the state was written.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        shown("acme/app#4", 1004L, "I_4");

        final ForgeIssuesRefused refused =
                refusedEdit(
                        new IssueChanges(
                                null,
                                null,
                                "completed",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                List.of("acme/app#4", "acme/app#4")));

        assertRefused(refused, "blockedBy");
        assertNothingWritten();
    }

    @Test
    void aParentOfAnotherOwnerIsRefusedBeforeAnyWrite() {
        // Harm: GitHub refuses a sub-issue across owners only after the title was written.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        shown("other/app#1", 2001L, "I_O1");

        final ForgeIssuesRefused refused =
                refusedEdit(
                        new IssueChanges(
                                "New title",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                "other/app#1",
                                null,
                                null));

        assertRefused(refused, "parent");
        assertNothingWritten();
    }

    @Test
    void aBlockerThatIsTheIssueItselfIsRefusedBeforeAnyWrite() {
        // Harm: an issue made to wait for itself, or the state written before GitHub refuses it.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");

        final ForgeIssuesRefused refused =
                refusedEdit(
                        new IssueChanges(
                                null,
                                null,
                                "completed",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                List.of(REFERENCE)));

        assertRefused(refused, "blockedBy");
        assertNothingWritten();
    }

    @Test
    void aParentAlsoAmongTheChildrenIsRefusedBeforeAnyWrite() {
        // Harm: a loop of sub-issues GitHub refuses halfway, after the parent was written.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        shown("acme/app#2", 1002L, "I_2");

        final ForgeIssuesRefused refused =
                refusedEdit(
                        new IssueChanges(
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                "acme/app#2",
                                List.of("acme/app#2"),
                                null));

        assertRefused(refused, "children");
        assertNothingWritten();
    }

    @Test
    void aPullRequestAsChildIsRefusedBeforeAnyWrite() {
        // Harm: a pull request made a sub-issue, or the title written before GitHub refuses it.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        rest.issuesHeld.put(
                "acme/app#5",
                Models.of(
                        Issue.class,
                        "id",
                        1005L,
                        "nodeId",
                        "PR_5",
                        "number",
                        5,
                        "pullRequest",
                        Models.of(IssuePullRequest.class)));

        final ForgeIssuesRefused refused =
                refusedEdit(
                        new IssueChanges(
                                "New title",
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                List.of("acme/app#5"),
                                null));

        assertRefused(refused, "children");
        assertNothingWritten();
    }

    @Test
    void aBlockerGitHubRefusesToShowIsRefusedNotAMissingIssue() {
        // Harm: the caller told the issue it edits does not exist, when only a blocker is hidden.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        shown("acme/app#4", 1004L, "I_4");
        final GitHub hiding =
                (GitHub)
                        Proxy.newProxyInstance(
                                GitHub.class.getClassLoader(),
                                new Class<?>[] {GitHub.class},
                                (proxy, method, arguments) -> {
                                    if (method.getName().equals("issue")
                                            && Long.valueOf(4L).equals(arguments[3])) {
                                        throw GitHubException.of(
                                                FailureKind.REFUSED,
                                                "Resource not accessible by integration",
                                                null);
                                    }
                                    try {
                                        return method.invoke(rest, arguments);
                                    } catch (final InvocationTargetException e) {
                                        throw e.getCause();
                                    }
                                });
        final IssueCall hidden = new IssueCall(WEB, TOKEN, hiding, projects, WHEN.plusSeconds(60));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.edit(
                                        hidden,
                                        ISSUE,
                                        new IssueChanges(
                                                "New title",
                                                null,
                                                null,
                                                null,
                                                null,
                                                null,
                                                null,
                                                null,
                                                null,
                                                List.of("acme/app#4")),
                                        "v1"));

        assertRefused(refused, "blockedBy");
        assertNothingWritten();
    }

    @Test
    void aHeldIssueFieldThatCannotBeSentBackRefusesTheEditBeforeAnyWrite() {
        // Harm: GitHub replaces every issue field value, so one not sent back is cleared for good.
        reads.add(tracked("v1", List.of(), null));
        rest.issuesHeld.put(
                REFERENCE,
                Models.of(
                        Issue.class,
                        "id",
                        1007L,
                        "nodeId",
                        "I_7",
                        "number",
                        7,
                        "issueFieldValues",
                        List.of(
                                Models.of(
                                        IssueFieldValue.class,
                                        "issueFieldId",
                                        40L,
                                        "dataType",
                                        IssueFieldValue.DataTypeEnum.MULTI_SELECT))));
        rest.issueFieldsHeld.add(priority());

        final ForgeIssuesRefused refused =
                refusedEdit(
                        new IssueChanges(
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                Map.of("Priority", "High"),
                                null,
                                null,
                                null));

        assertRefused(refused, "Priority");
        assertNothingWritten();
    }

    @Test
    void aStateChangeAnsweredWithNoPartIsWriteOutcomeUnknown() {
        // Harm: an edit answered as made while the issue may still be open.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        projects.batchesOnce.put(
                "closeIssues", new Batch<>(List.of(), null, Duration.ofSeconds(1)));

        final ForgeIssuesRefused refused = refusedEdit(stateOnly("completed"));

        assertThat(refused.reason())
                .as("no part says whether the issue was closed")
                .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
    }

    @Test
    void aStatePartRefusedKeepsGitHubsWordsAsTheCause() {
        // Harm: the reason GitHub gave lost, so nobody can tell why the state stayed.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        projects.batchesOnce.put(
                "closeIssues",
                new Batch<>(
                        List.of(Batch.Outcome.<String>refused("Issue is locked")),
                        null,
                        Duration.ofSeconds(1)));

        final ForgeIssuesRefused refused = refusedEdit(stateOnly("completed"));

        assertRefused(refused, "state");
        assertThat(refused.getCause())
                .as("GitHub's words for the part kept as the cause")
                .hasMessageContaining("Issue is locked");
    }

    @Test
    void aStatePartRefusedForTheRateHoldsThePaceForItsSecondsRoundedUp() {
        // Harm: a wait answered as one second too short, and the next call sent into the limit.
        reads.add(tracked("v1", List.of(), null));
        shown(REFERENCE, 1007L, "I_7");
        projects.batchesOnce.put(
                "closeIssues",
                new Batch<>(
                        List.of(Batch.Outcome.<String>rateLimited("API rate limit exceeded")),
                        null,
                        Duration.ofMillis(1500)));

        final ForgeIssuesRefused refused = refusedEdit(stateOnly("completed"));

        assertThat(refused.reason())
                .as("the part was refused for the rate")
                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
        assertThat(refused.retryAfterSeconds()).as("a second and a half rounded up").isEqualTo(2L);
        assertThat(refused.getCause())
                .as("GitHub's words for the part kept as the cause")
                .hasMessageContaining("API rate limit exceeded");
        final ForgeIssuesRefused next =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.write(
                                        call,
                                        PROJECT,
                                        List.of(
                                                new BoardChange(
                                                        "acme/app#1",
                                                        BoardChange.Place.ADD,
                                                        Map.of()))));
        assertThat(next.reason())
                .as("the pace holds the next call")
                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
        assertThat(projects.calls("projectFields"))
                .as("nothing is asked while the pace holds")
                .isEmpty();
    }

    @Test
    void aBoardFieldTheProjectLacksIsSetOnTheOwnersIssueFieldKeepingTheOthers() {
        // Harm: the planner's Priority, an organization's issue field, refused on every board
        // write, or the issue's other field values cleared by the update.
        projects.fieldPages.add(board());
        rest.issuesHeld.put(
                "acme/app#1",
                Models.of(
                        Issue.class,
                        "id",
                        1001L,
                        "nodeId",
                        "I_1",
                        "number",
                        1,
                        "issueFieldValues",
                        List.of(
                                Models.of(
                                        IssueFieldValue.class,
                                        "issueFieldId",
                                        50L,
                                        "dataType",
                                        IssueFieldValue.DataTypeEnum.TEXT,
                                        "value",
                                        "keep me"))));
        rest.issueFieldsHeld.add(priority());
        projects.onBoard.put("I_1", onBoard("I_1", "item-1"));

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(
                                new BoardChange(
                                        "acme/app#1",
                                        BoardChange.Place.KEEP,
                                        Map.of("Priority", "High", "Size", "3"))));

        assertThat(outcomes)
                .as("both fields set")
                .containsExactly(new BoardOutcome("acme/app#1", BoardOutcome.Outcome.DONE, null));
        assertThat(projects.calls("setFieldValues"))
                .as("the project's field set on the item")
                .extracting(called -> called.arguments().get(1))
                .containsExactly(List.of(GitHubGraphQl.FieldValue.number("item-1", "F_size", 3.0)));
        assertThat(rest.calls("updateIssue"))
                .as("the issue field set by one update of the issue")
                .singleElement()
                .extracting(called -> ((IssuesUpdateRequest) called.arguments().get(1)))
                .satisfies(
                        update ->
                                assertThat(update.issueFieldValues())
                                        .as("the value held sent back, the one given set")
                                        .extracting(
                                                IssuesUpdateRequestIssueFieldValuesInner::fieldId,
                                                IssuesUpdateRequestIssueFieldValuesInner::value)
                                        .containsExactly(
                                                org.assertj.core.groups.Tuple.tuple(50L, "keep me"),
                                                org.assertj.core.groups.Tuple.tuple(31L, "High")));
    }

    @Test
    void aBoardFieldNeitherTheProjectNorTheOwnerHoldsIsRefusedAndNothingWritten() {
        // Harm: an issue added to the board for a change that cannot be made whole.
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "I_1");
        rest.issueFieldsHeld.add(priority());

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(
                                new BoardChange(
                                        "acme/app#1", BoardChange.Place.ADD, Map.of("Nope", "x"))));

        assertThat(outcomes)
                .as("the field no one holds named")
                .containsExactly(
                        new BoardOutcome("acme/app#1", BoardOutcome.Outcome.REFUSED, "Nope"));
        assertNothingWritten();
    }

    @Test
    void aBoardChangeWhoseBoardReadFailsEndsItselfAndTheNextGoesOn() {
        // Harm: one issue GitHub will not show ending the whole write, and the outcomes of the
        // changes already made lost with it.
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "I_1");
        shown("acme/app#2", 1002L, "I_2");
        shown("acme/app#3", 1003L, "I_3");
        projects.onBoard.put("I_3", onBoard("I_3", "item-3"));
        projects.readFailingOnce.put(
                "issueBoard", GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null));
        projects.failingOnce.put(
                "issueBoard", GitHubException.of(FailureKind.MALFORMED, "too many projects", null));

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(
                                new BoardChange(
                                        "acme/app#1", BoardChange.Place.KEEP, Map.of("Size", "1")),
                                new BoardChange(
                                        "acme/app#2", BoardChange.Place.KEEP, Map.of("Size", "2")),
                                new BoardChange(
                                        "acme/app#3",
                                        BoardChange.Place.KEEP,
                                        Map.of("Size", "3"))));

        assertThat(outcomes)
                .as("each failure ends its own change only")
                .containsExactly(
                        new BoardOutcome("acme/app#1", BoardOutcome.Outcome.NO_SUCH_ISSUE, null),
                        new BoardOutcome("acme/app#2", BoardOutcome.Outcome.UNKNOWN, null),
                        new BoardOutcome("acme/app#3", BoardOutcome.Outcome.DONE, null));
    }

    @Test
    void aBoardChangeOnAnIssueWithoutNodeIdIsUnknownAndTheNextGoesOn() {
        // Harm: one odd answer of GitHub's ending the whole write.
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "");
        shown("acme/app#3", 1003L, "I_3");

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(
                                new BoardChange("acme/app#1", BoardChange.Place.ADD, Map.of()),
                                new BoardChange("acme/app#3", BoardChange.Place.ADD, Map.of())));

        assertThat(outcomes)
                .as("the first unknown, the next made")
                .containsExactly(
                        new BoardOutcome("acme/app#1", BoardOutcome.Outcome.UNKNOWN, null),
                        new BoardOutcome("acme/app#3", BoardOutcome.Outcome.DONE, null));
    }

    @Test
    void aPullRequestInABoardChangeIsNoSuchIssueAndNotAdded() {
        // Harm: a pull request put on the board as if it were an issue.
        projects.fieldPages.add(board());
        rest.issuesHeld.put(
                "acme/app#5",
                Models.of(
                        Issue.class,
                        "id",
                        1005L,
                        "nodeId",
                        "PR_5",
                        "number",
                        5,
                        "pullRequest",
                        Models.of(IssuePullRequest.class)));

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(new BoardChange("acme/app#5", BoardChange.Place.ADD, Map.of())));

        assertThat(outcomes)
                .as("no issue of that number")
                .containsExactly(
                        new BoardOutcome("acme/app#5", BoardOutcome.Outcome.NO_SUCH_ISSUE, null));
        assertNothingWritten();
    }

    @Test
    void keepingAnIssueOffTheBoardWithoutFieldsIsRefusedItsPlace() {
        // Harm: a keep answered done for an issue the board does not hold.
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "I_1");
        projects.onBoard.put("I_1", onBoard("I_1", null));

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(new BoardChange("acme/app#1", BoardChange.Place.KEEP, Map.of())));

        assertThat(outcomes)
                .as("kept where it is names an issue on the board")
                .containsExactly(
                        new BoardOutcome("acme/app#1", BoardOutcome.Outcome.REFUSED, "place"));
        assertThat(projects.calls("issueBoard")).as("the board is asked").hasSize(1);
    }

    @Test
    void clearingAFieldGitHubKeepsItselfIsRefusedBeforeTheIssueIsAdded() {
        // Harm: the issue added to the board, then the clearing refused: half a change.
        projects.fieldPages.add(
                board(new GitHubGraphQl.ProjectField("F_title", "Title", "TITLE", List.of(), 13L)));
        shown("acme/app#1", 1001L, "I_1");

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(
                                new BoardChange(
                                        "acme/app#1", BoardChange.Place.ADD, Map.of("Title", ""))));

        assertThat(outcomes)
                .as("the field GitHub keeps itself named")
                .containsExactly(
                        new BoardOutcome("acme/app#1", BoardOutcome.Outcome.REFUSED, "Title"));
        assertNothingWritten();
    }

    @Test
    void aBoardWriteStopsUnsentWhenTheNextTurnComesAtTheCallsDeadline() {
        // Harm: writes sent after the call gave up, which Porelo then sends again: twice.
        projects.fieldPages.add(board());
        final List<BoardChange> changes = new java.util.ArrayList<>();
        for (int number = 1; number <= 8; number++) {
            shown("acme/app#" + number, 1000L + number, "I_" + number);
            changes.add(new BoardChange("acme/app#" + number, BoardChange.Place.ADD, Map.of()));
        }
        final IssueCall shortCall = new IssueCall(WEB, TOKEN, rest, projects, WHEN.plusSeconds(2));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class, () -> writes.write(shortCall, PROJECT, changes));

        assertThat(refused.reason())
                .as("the turn at the deadline answered Unreachable, the call's time spent")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
        assertThat(projects.calls("addProjectItems"))
                .as("the writes whose turn comes at the deadline are never sent")
                .hasSizeLessThan(8);
    }

    @Test
    void removingAnIssueTakesItsItemOffTheBoard() {
        // Harm: a removal refused for good, or the issue deleted from the tracker.
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "I_1");
        projects.onBoard.put("I_1", onBoard("I_1", "item-1"));

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(new BoardChange("acme/app#1", BoardChange.Place.REMOVE, Map.of())));

        assertThat(outcomes)
                .as("taken off the board")
                .containsExactly(new BoardOutcome("acme/app#1", BoardOutcome.Outcome.DONE, null));
        assertThat(projects.calls("deleteProjectItems"))
                .as("its item deleted from the project, once")
                .singleElement()
                .extracting(FakeGitHub.Call::arguments)
                .isEqualTo(List.of("P_1", List.of("item-1")));
    }

    @Test
    void removingAnIssueNotOnTheBoardIsDoneWithoutAWrite() {
        // Harm: a write sent for nothing, or a removal refused for an issue already off.
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "I_1");
        projects.onBoard.put("I_1", onBoard("I_1", null));

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(new BoardChange("acme/app#1", BoardChange.Place.REMOVE, Map.of())));

        assertThat(outcomes)
                .as("it is off already")
                .containsExactly(new BoardOutcome("acme/app#1", BoardOutcome.Outcome.DONE, null));
        assertNothingWritten();
    }

    @Test
    void aRemovalGitHubRefusesIsRefusedItsPlace() {
        // Harm: a removal answered done while the item stays on the board.
        projects.fieldPages.add(board());
        shown("acme/app#1", 1001L, "I_1");
        projects.onBoard.put("I_1", onBoard("I_1", "item-1"));
        projects.refusingParts.add("deleteProjectItems");

        final List<BoardOutcome> outcomes =
                writes.write(
                        call,
                        PROJECT,
                        List.of(new BoardChange("acme/app#1", BoardChange.Place.REMOVE, Map.of())));

        assertThat(outcomes)
                .as("the place GitHub would not change named")
                .containsExactly(
                        new BoardOutcome("acme/app#1", BoardOutcome.Outcome.REFUSED, "place"));
    }

    private ForgeIssuesRefused refusedEdit(final IssueChanges changes) {
        return catchThrowableOfType(
                ForgeIssuesRefused.class, () -> writes.edit(call, ISSUE, changes, "v1"));
    }

    private static IssueChanges stateOnly(final String state) {
        return new IssueChanges(null, null, state, null, null, null, null, null, null, null);
    }

    private static void assertRefused(final ForgeIssuesRefused refused, final String field) {
        assertThat(refused.reason())
                .as("a member GitHub cannot hold")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the member refused").isEqualTo(field);
    }

    private void assertNothingWritten() {
        assertThat(rest.calls)
                .as("nothing written by REST")
                .extracting(FakeGitHub.Call::method)
                .doesNotContain(
                        "updateIssue",
                        "addSubIssue",
                        "removeSubIssue",
                        "reprioritizeSubIssue",
                        "addBlockedBy",
                        "removeBlockedBy");
        assertThat(projects.calls)
                .as("nothing written by GraphQL")
                .extracting(FakeGitHub.Call::method)
                .doesNotContain(
                        "closeIssues",
                        "reopenIssues",
                        "addProjectItems",
                        "setFieldValues",
                        "deleteProjectItems");
    }

    private static TrackerIssue tracked(
            final String version, final List<String> children, final @Nullable String parent) {
        return new TrackerIssue(
                REFERENCE,
                "https://github.com/acme/app/issues/7",
                "Old title",
                "",
                "open",
                List.of("completed", "not planned"),
                null,
                List.of(),
                List.of(),
                Map.of(),
                parent,
                children,
                List.of(),
                version,
                "2026-01-01T00:00:00Z",
                null,
                null,
                null,
                null,
                Map.of(),
                "https://github.com/acme/app",
                7L);
    }

    private void shown(final String reference, final long id, final String nodeId) {
        final References.Issue issue = References.issue(reference);
        rest.issuesHeld.put(
                reference,
                Models.of(Issue.class, "id", id, "nodeId", nodeId, "number", (int) issue.number()));
    }

    private static IssueField priority() {
        return Models.of(
                IssueField.class,
                "id",
                31L,
                "name",
                "Priority",
                "dataType",
                IssueField.DataTypeEnum.SINGLE_SELECT,
                "options",
                List.of(
                        Models.of(IssueFieldOptionsInner.class, "id", 1L, "name", "High"),
                        Models.of(IssueFieldOptionsInner.class, "id", 2L, "name", "Low")));
    }

    private static GraphQlCost cost() {
        return new GraphQlCost(1, 4999, WHEN.plusSeconds(3600));
    }

    private static GitHubGraphQl.ProjectFields board(final GitHubGraphQl.ProjectField... more) {
        final List<GitHubGraphQl.ProjectField> fields = new java.util.ArrayList<>(List.of(more));
        fields.addAll(
                List.of(
                        new GitHubGraphQl.ProjectField(
                                "F_status",
                                "Status",
                                "SINGLE_SELECT",
                                List.of(
                                        new GitHubGraphQl.FieldOption(
                                                "opt-todo", "Todo", null, null),
                                        new GitHubGraphQl.FieldOption(
                                                "opt-done", "Done", null, null)),
                                11L),
                        new GitHubGraphQl.ProjectField(
                                "F_size", "Size", "NUMBER", List.of(), 12L)));
        return new GitHubGraphQl.ProjectFields(
                "P_1", "Board", WHEN, fields, new GitHubGraphQl.PageInfo(false, null), cost());
    }

    private static GitHubGraphQl.IssueOnBoard onBoard(
            final String nodeId, final @Nullable String itemId) {
        final GitHubGraphQl.IssueRefs none =
                new GitHubGraphQl.IssueRefs(List.of(), new GitHubGraphQl.PageInfo(false, null), 0);
        return new GitHubGraphQl.IssueOnBoard(
                new GitHubGraphQl.BoardIssue(
                        nodeId,
                        1L,
                        1,
                        "A title",
                        "",
                        "OPEN",
                        null,
                        WHEN,
                        "acme/app",
                        List.of(),
                        null,
                        none,
                        none,
                        new GitHubGraphQl.PageInfo(false, null),
                        null,
                        null,
                        List.of(),
                        0,
                        List.of(),
                        null,
                        "NONE"),
                itemId,
                List.of(),
                new GitHubGraphQl.PageInfo(false, null),
                0,
                false);
    }
}
