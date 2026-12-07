package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.fuin.porelo.build.github.issues.IssueFixtures.BOARD;
import static org.fuin.porelo.build.github.issues.IssueFixtures.Built;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ORG;
import static org.fuin.porelo.build.github.issues.IssueFixtures.PROJECT_ID;
import static org.fuin.porelo.build.github.issues.IssueFixtures.REPOSITORY;
import static org.fuin.porelo.build.github.issues.IssueFixtures.SCOPE;
import static org.fuin.porelo.build.github.issues.IssueFixtures.Scene;
import static org.fuin.porelo.build.github.issues.IssueFixtures.TOKEN;
import static org.fuin.porelo.build.github.issues.IssueFixtures.more;
import static org.fuin.porelo.build.github.issues.IssueFixtures.number;
import static org.fuin.porelo.build.github.issues.IssueFixtures.offBoard;
import static org.fuin.porelo.build.github.issues.IssueFixtures.onBoard;
import static org.fuin.porelo.build.github.issues.IssueFixtures.option;
import static org.fuin.porelo.build.github.issues.IssueFixtures.ref;
import static org.fuin.porelo.build.github.issues.IssueFixtures.rest;
import static org.fuin.porelo.build.github.issues.IssueFixtures.restIssue;
import static org.fuin.porelo.build.github.issues.IssueFixtures.text;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueFieldValue;
import org.fuin.porelo.forge.github.model.IssueFieldValueSingleSelectOption;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.junit.jupiter.api.Test;

class IssueReadsTest {

    private final Scene scene = new Scene();

    private final IssueReads reads = new IssueReads(new Pace());

    private final References.Issue seven = new References.Issue(ORG, "app", 7);

    @Test
    void anIssueIsAnsweredWithItsOwnFieldsItsBoardValuesAndItsReferences() {
        scene.withBoard();
        scene.rest.issuesHeld.put(REPOSITORY + "#7", ownedIssue());
        final Built built = new Built("I_7", 7);
        built.labels = List.of("bug");
        built.parentId = "I_1";
        built.children = List.of(ref("I_8", 8));
        built.blockedBy = List.of(ref("I_9", 9));
        built.type = "Story";
        scene.projects.onBoard.put(
                PROJECT_ID + " I_7",
                onBoard(
                        built.issue(),
                        List.of(
                                option("F_status", "Done"),
                                number("F_estimate", 3.0),
                                text("F_title", "Read the board"))));
        scene.projects.onBoard.put(PROJECT_ID + " I_1", offBoard(new Built("I_1", 1).issue()));

        final TrackerIssue issue = reads.issue(scene.call, seven, References.project(BOARD));

        assertThat(issue.reference())
                .as("GitHub's own text for the issue")
                .isEqualTo(REPOSITORY + "#7");
        assertThat(issue.url())
                .as("the address a person opens")
                .isEqualTo("https://github.com/" + REPOSITORY + "/issues/7");
        assertThat(issue.state()).as("an open issue").isEqualTo("open");
        assertThat(issue.transitions())
                .as("an open issue closes either way")
                .containsExactly("completed", "not planned");
        assertThat(issue.type()).as("the issue type's name").isEqualTo("Story");
        assertThat(issue.labels()).as("its labels").containsExactly("bug");
        assertThat(issue.assignees()).as("the logins REST names").containsExactly("carol");
        assertThat(issue.fields())
                .as("board values as text, Title left out, the issue's own field")
                .containsExactlyInAnyOrderEntriesOf(
                        Map.of("Status", "Done", "Estimate", "3", "Priority", "High"));
        assertThat(issue.fieldsSet())
                .as("when each board value was set")
                .containsEntry("Status", "2026-11-29T10:00:00Z")
                .containsEntry("Estimate", "2026-11-29T10:00:00Z");
        assertThat(issue.parent())
                .as("the parent named by its reference, read by its node id")
                .isEqualTo(REPOSITORY + "#1");
        assertThat(issue.children()).as("its sub-issues").containsExactly(REPOSITORY + "#8");
        assertThat(issue.blockedBy()).as("what it waits for").containsExactly(REPOSITORY + "#9");
        assertThat(issue.author()).as("the login that opened it").isEqualTo("alice");
        assertThat(issue.authorStanding())
                .as("GitHub's author association")
                .isEqualTo(TrackerIssue.Standing.MEMBER);
        assertThat(issue.archived()).as("an item on the board").isFalse();
        assertThat(issue.closed()).as("an open issue was never closed").isNull();
        assertThat(issue.updated()).as("RFC 3339 in UTC").isEqualTo("2026-11-30T08:15:00Z");
        assertThat(issue.scope()).as("the repository's address").isEqualTo(SCOPE);
        assertThat(issue.number()).as("its number").isEqualTo(7L);
        assertThat(issue.version())
                .as("an opaque token of 40 hexadecimal digits")
                .matches("[0-9a-f]{40}");
        assertThat(scene.projects.reads("issueBoard").get(0).arguments())
                .as("the issue read by its node id with the board's project")
                .containsExactly(List.of("I_7"), PROJECT_ID);
    }

    @Test
    void anIssueClosedAsNotPlannedAnswersThatStateAndOnlyOpenAsItsTransition() {
        scene.rest.issuesHeld.put(REPOSITORY + "#7", restIssue("I_7", 7, "alice", null));
        final Built built = new Built("I_7", 7);
        built.state = "CLOSED";
        built.stateReason = "NOT_PLANNED";
        built.closedAt = Instant.parse("2026-11-30T08:00:00Z");
        scene.projects.onBoard.put(IssueLists.NO_PROJECT + " I_7", offBoard(built.issue()));

        final TrackerIssue issue = reads.issue(scene.call, seven, null);

        assertThat(issue.state())
                .as("GitHub's reason names the closed state")
                .isEqualTo("not planned");
        assertThat(issue.transitions()).as("a closed issue only reopens").containsExactly("open");
        assertThat(issue.closed()).as("when it was closed").isEqualTo("2026-11-30T08:00:00Z");
        assertThat(issue.archived()).as("no board was read").isNull();
        assertThat(issue.authorStanding()).as("GitHub named no association").isNull();
        assertThat(scene.projects.reads("projectFields")).as("no board was asked for").isEmpty();
    }

    @Test
    void anIssueClosedWithoutAReasonIsCompleted() {
        scene.rest.issuesHeld.put(REPOSITORY + "#7", restIssue("I_7", 7, "alice", null));
        final Built built = new Built("I_7", 7);
        built.state = "CLOSED";
        built.closedAt = Instant.parse("2026-11-30T08:00:00Z");
        scene.projects.onBoard.put(IssueLists.NO_PROJECT + " I_7", offBoard(built.issue()));

        assertThat(reads.issue(scene.call, seven, null).state())
                .as("GitHub closes without a reason as completed")
                .isEqualTo("completed");
    }

    @Test
    void everyListGitHubCutIsReadWhole() {
        scene.withBoard();
        scene.rest.issuesHeld.put(REPOSITORY + "#7", restIssue("I_7", 7, "alice", null));
        final Built built = new Built("I_7", 7);
        built.labels = List.of("bug");
        built.labelsPage = more("L1");
        built.children = List.of(ref("I_8", 8));
        built.childrenPage = more("S1");
        built.blockedBy = List.of(ref("I_9", 9));
        built.blockedByPage = more("B1");
        scene.projects.onBoard.put(
                PROJECT_ID + " I_7",
                new GitHubGraphQl.IssueOnBoard(
                        built.issue(),
                        "ITEM_I_7",
                        List.of(option("F_status", "Todo")),
                        more("V1"),
                        2,
                        false));
        scene.projects.labelPages.put("I_7 L1", rest(List.of("ux")));
        scene.projects.subIssuePages.put("I_7 S1", rest(List.of(ref("I_10", 10))));
        scene.projects.blockerPages.put("I_7 B1", rest(List.of(ref("I_11", 11))));
        scene.projects.valuePages.put("ITEM_I_7 V1", rest(List.of(text("F_note", "later"))));

        final TrackerIssue issue = reads.issue(scene.call, seven, References.project(BOARD));

        assertThat(issue.labels()).as("labels past the first page").containsExactly("bug", "ux");
        assertThat(issue.children())
                .as("sub-issues past the first page")
                .containsExactly(REPOSITORY + "#8", REPOSITORY + "#10");
        assertThat(issue.blockedBy())
                .as("blockers past the first page")
                .containsExactly(REPOSITORY + "#9", REPOSITORY + "#11");
        assertThat(issue.fields())
                .as("values past the first page")
                .containsEntry("Status", "Todo")
                .containsEntry("Note", "later");
    }

    @Test
    void anIssueGitHubDoesNotShowAnswersNoSuchIssueWithGitHubsFailureAsCause() {
        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class, () -> reads.issue(scene.call, seven, null));

        assertThat(refused.reason())
                .as("GitHub's 404 for the issue")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        assertThat(refused.getCause())
                .as("GitHub's own failure is kept")
                .isInstanceOf(GitHubException.class);
    }

    @Test
    void aPullRequestOfTheNumberAnswersNoSuchIssue() {
        scene.rest.issuesHeld.put(REPOSITORY + "#7", IssueFixtures.restPull("PR_7", 7));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class, () -> reads.issue(scene.call, seven, null));

        assertThat(refused.reason())
                .as("a pull request is no issue")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
    }

    @Test
    void aBoardGitHubDoesNotShowAnswersNoSuchScope() {
        scene.rest.issuesHeld.put(REPOSITORY + "#7", restIssue("I_7", 7, "alice", null));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> reads.issue(scene.call, seven, References.project(BOARD)));

        assertThat(refused.reason())
                .as("GitHub's 404 for the project")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
    }

    @Test
    void theTokenIsInNoErrorNorInAnyOfItsCauses() {
        // GitHub's words that named the token, as the forge client throws them: it scrubs every
        // credential the request carried before it makes its failure.
        final GitHubException failure =
                GitHubException.of(
                        FailureKind.CREDENTIAL_REFUSED, "Bad credentials: [redacted]", null);
        scene.rest.failing.put("issue", failure);

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class, () -> reads.issue(scene.call, seven, null));

        assertThat(refused.reason())
                .as("GitHub refused the token")
                .isEqualTo(ForgeIssuesRefused.Reason.CREDENTIAL_REFUSED);
        assertThat(refused.getCause()).as("GitHub's own failure kept").isSameAs(failure);
        assertThat(chain(refused))
                .as("no error of the chain, its causes and suppressed ones, names the token")
                .isNotEmpty()
                .allSatisfy(
                        text ->
                                assertThat(text)
                                        .as("one error's text and message")
                                        .doesNotContain(TOKEN));
        assertThat(String.valueOf(scene.call))
                .as("the call's text never names the token")
                .doesNotContain(TOKEN);
    }

    @Test
    void aQueryGitHubEndsForItsResourceLimitIsUnreachableNotMissing() {
        final GitHubException failure =
                GitHubException.of(
                        FailureKind.REFUSED, "Resource limits for this query exceeded", null);

        final ForgeIssuesRefused refused =
                IssueFailures.of(failure, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);

        assertThat(refused.reason())
                .as("a query too costly says nothing of whether the project exists")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
        assertThat(refused.getCause()).as("GitHub's own failure kept").isSameAs(failure);
    }

    @Test
    void aRateLimitWaitUnderASecondIsAnsweredAsOneWholeSecond() {
        final ForgeIssuesRefused refused =
                IssueFailures.of(
                        GitHubException.of(
                                FailureKind.RATE_LIMITED, "slow down", Duration.ofMillis(1500)),
                        ForgeIssuesRefused.Reason.NO_SUCH_ISSUE,
                        false);

        assertThat(refused.retryAfterSeconds())
                .as("rounded up, so the caller never asks again before GitHub's wait ends")
                .isEqualTo(2);
        assertThat(
                        IssueFailures.of(
                                        GitHubException.of(
                                                FailureKind.RATE_LIMITED,
                                                "slow down",
                                                Duration.ofMillis(500)),
                                        ForgeIssuesRefused.Reason.NO_SUCH_ISSUE,
                                        false)
                                .retryAfterSeconds())
                .as("a wait under a second is never answered as none")
                .isEqualTo(1);
    }

    @Test
    void anIssueFieldNamedAsABoardFieldStandsForItWithoutTheBoardsTime() {
        scene.withBoard();
        scene.rest.issuesHeld.put(REPOSITORY + "#7", issueWithField("Status", "Blocked"));
        scene.projects.onBoard.put(
                PROJECT_ID + " I_7",
                onBoard(
                        new Built("I_7", 7).issue(),
                        List.of(option("F_status", "Done"), number("F_estimate", 3.0))));

        final TrackerIssue issue = reads.issue(scene.call, seven, References.project(BOARD));

        assertThat(issue.fields())
                .as("the issue's own value stands for the board's of the same name")
                .containsEntry("Status", "Blocked");
        assertThat(issue.fieldsSet())
                .as("the board's time is not the time of the issue's own value")
                .doesNotContainKey("Status")
                .containsEntry("Estimate", "2026-11-29T10:00:00Z");
    }

    @Test
    void theVersionIsTheSameWithAndWithoutTheBoardAndChangesWithTheIssue() {
        scene.withBoard();
        scene.rest.issuesHeld.put(REPOSITORY + "#7", restIssue("I_7", 7, "alice", null));
        final GitHubGraphQl.BoardIssue issue = new Built("I_7", 7).issue();
        scene.projects.onBoard.put(IssueLists.NO_PROJECT + " I_7", offBoard(issue));
        scene.projects.onBoard.put(
                PROJECT_ID + " I_7", onBoard(issue, List.of(number("F_estimate", 3.0))));
        final String first = reads.issue(scene.call, seven, References.project(BOARD)).version();
        final String again = reads.issue(scene.call, seven, References.project(BOARD)).version();
        final String withoutBoard = reads.issue(scene.call, seven, null).version();
        scene.projects.onBoard.put(
                PROJECT_ID + " I_7", onBoard(issue, List.of(number("F_estimate", 5.0))));
        final String valueChanged =
                reads.issue(scene.call, seven, References.project(BOARD)).version();
        final Built retitled = new Built("I_7", 7);
        retitled.title = "Read the whole board";
        scene.projects.onBoard.put(IssueLists.NO_PROJECT + " I_7", offBoard(retitled.issue()));

        final String issueChanged = reads.issue(scene.call, seven, null).version();

        assertThat(again)
                .as("an unchanged issue keeps its version, so an Edit matches it")
                .isEqualTo(first);
        assertThat(withoutBoard)
                .as("Edit reads without the board and must match a version the board read gave")
                .isEqualTo(first);
        assertThat(valueChanged)
                .as("a board value alone, which Edit never writes, leaves the version")
                .isEqualTo(first);
        assertThat(issueChanged).as("a change of the issue changes it").isNotEqualTo(first);
    }

    @Test
    void everyRequestCarriesTheTokenLentForTheCall() {
        scene.rest.issuesHeld.put(REPOSITORY + "#7", restIssue("I_7", 7, "alice", null));
        scene.projects.onBoard.put(
                IssueLists.NO_PROJECT + " I_7", offBoard(new Built("I_7", 7).issue()));

        reads.issue(scene.call, seven, null);

        assertThat(scene.rest.calls)
                .as("the REST read")
                .extracting(call -> call.token())
                .containsOnly(TOKEN);
        assertThat(scene.projects.reads)
                .as("the GraphQL reads")
                .extracting(FakeGitHubProjects.Read::token)
                .containsOnly(TOKEN);
    }

    /** Every error of the chain from the one given, causes and suppressed ones too, as text. */
    private static List<String> chain(final Throwable first) {
        final List<String> texts = new java.util.ArrayList<>();
        final java.util.Deque<Throwable> open = new java.util.ArrayDeque<>(List.of(first));
        final java.util.Set<Throwable> seen =
                java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        while (!open.isEmpty()) {
            final Throwable at = open.pop();
            if (!seen.add(at)) {
                continue;
            }
            texts.add(at + " " + at.getMessage());
            if (at.getCause() != null) {
                open.push(at.getCause());
            }
            open.addAll(List.of(at.getSuppressed()));
        }
        return texts;
    }

    private static Issue issueWithField(final String name, final String option) {
        return Models.of(
                Issue.class,
                "nodeId",
                "I_7",
                "number",
                7,
                "htmlUrl",
                java.net.URI.create("https://github.com/" + REPOSITORY + "/issues/7"),
                "state",
                "open",
                "title",
                "Read the board",
                "updatedAt",
                OffsetDateTime.ofInstant(IssueFixtures.UPDATED, ZoneOffset.UTC),
                "issueFieldValues",
                List.of(
                        Models.of(
                                IssueFieldValue.class,
                                "issueFieldName",
                                name,
                                "dataType",
                                IssueFieldValue.DataTypeEnum.SINGLE_SELECT,
                                "singleSelectOption",
                                Models.of(
                                        IssueFieldValueSingleSelectOption.class, "name", option))));
    }

    private static Issue ownedIssue() {
        return Models.of(
                Issue.class,
                "nodeId",
                "I_7",
                "number",
                7,
                "htmlUrl",
                java.net.URI.create("https://github.com/" + REPOSITORY + "/issues/7"),
                "state",
                "open",
                "title",
                "Read the board",
                "updatedAt",
                OffsetDateTime.ofInstant(IssueFixtures.UPDATED, ZoneOffset.UTC),
                "user",
                Models.of(SimpleUser.class, "login", "alice"),
                "assignees",
                List.of(Models.of(SimpleUser.class, "login", "carol")),
                "authorAssociation",
                AuthorAssociation.MEMBER,
                "issueFieldValues",
                List.of(
                        Models.of(
                                IssueFieldValue.class,
                                "issueFieldName",
                                "Priority",
                                "dataType",
                                IssueFieldValue.DataTypeEnum.SINGLE_SELECT,
                                "singleSelectOption",
                                Models.of(
                                        IssueFieldValueSingleSelectOption.class, "name", "High"))));
    }
}
