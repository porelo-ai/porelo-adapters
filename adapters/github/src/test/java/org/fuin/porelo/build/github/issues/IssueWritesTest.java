package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GraphQlCost;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.forge.github.model.IssueFieldOptionsInner;
import org.fuin.porelo.forge.github.model.IssuePullRequest;
import org.fuin.porelo.forge.github.model.IssuesCreateRequest;
import org.fuin.porelo.forge.github.model.Label;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueComment;
import org.fuin.porelo.issues.api.IssueLabel;
import org.fuin.porelo.issues.api.LabelChanges;
import org.fuin.porelo.issues.api.NewIssue;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class IssueWritesTest {

    private static final String WEB = "https://github.com/";

    private static final String TOKEN = "token-lent-for-the-test";

    private static final String BOARD = "https://github.com/orgs/acme/projects/3";

    private static final References.Repository REPOSITORY =
            new References.Repository("acme", "app");

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final FakeGitHubProjects projects = new FakeGitHubProjects(rest.guard);

    private final IssueCall call =
            new IssueCall(WEB, TOKEN, rest, projects, Instant.now().plusSeconds(60));

    /** Each read back, as {@code <reference> <board or none>}. */
    private final List<String> readBack = new ArrayList<>();

    private final IssueWrites writes =
            new IssueWrites(
                    new Pace(),
                    (asked, issue, board) -> {
                        readBack.add(issue.reference() + " " + (board == null ? "none" : board));
                        return tracked(issue);
                    });

    @Test
    void aCreateWithABoardFieldsAParentAndABlockerSendsEachWriteOnceInOrder() {
        held(7);
        held(9);
        board();

        final TrackerIssue answered =
                writes.create(
                        call,
                        REPOSITORY,
                        issue(
                                Map.of("Status", "Ready", "Size", "M"),
                                "acme/app#7",
                                List.of("acme/app#9"),
                                BOARD));

        assertThat(rest.calls.stream().map(FakeGitHub.Call::method))
                .as("the parent and the blocker are read before the create, the links follow it")
                .containsExactly("issue", "issue", "createIssue", "addSubIssue", "addBlockedBy");
        assertThat(projects.calls.stream().map(FakeGitHub.Call::method))
                .as("the board's fields are read before, its writes sent once each after")
                .containsExactly("projectFields", "addProjectItems", "setFieldValues");
        assertThat(projects.calls("addProjectItems").get(0).arguments())
                .as("the issue made is placed on the board")
                .containsExactly("PVT_1", List.of("I_41"));
        assertThat(projects.calls("setFieldValues").get(0).arguments().get(1))
                .as("the option is set by its id, the text as given, on the new item")
                .isEqualTo(
                        List.of(
                                GitHubGraphQl.FieldValue.text("PVTI_I_41", "F_size", "M"),
                                GitHubGraphQl.FieldValue.option(
                                        "PVTI_I_41", "F_status", "O_ready")));
        assertThat(rest.calls("addSubIssue").get(0))
                .as("the parent takes the new issue by its id")
                .isEqualTo(
                        new FakeGitHub.Call(
                                "addSubIssue", TOKEN, "acme", "app", List.of(7L, 1041L, false)));
        assertThat(rest.calls("addBlockedBy").get(0).arguments())
                .as("the new issue waits for the blocker named by its id")
                .containsExactly(41L, 1009L);
        final IssuesCreateRequest request = rest.issueRequests.get(0);
        assertThat(request.issueFieldValues())
                .as("a field kept on the board is not sent as an issue field")
                .isNull();
        assertThat(request.title()).as("the title asked for").isEqualTo("Title");
        assertThat(request.body()).as("the body asked for").isEqualTo("Body");
        assertThat(request.type()).as("the issue type asked for").isEqualTo("Task");
        assertThat(request.labels()).as("the labels asked for").containsExactly("bug");
        assertThat(request.assignees()).as("the assignees asked for").containsExactly("ada");
        assertThat(readBack)
                .as("the answer is the issue read back with its board")
                .containsExactly("acme/app#41 " + new References.Project("acme", false, 3));
        assertThat(answered.reference()).as("the issue made is answered").isEqualTo("acme/app#41");
    }

    @Test
    void aFieldTheBoardLacksIsRefusedBeforeAnythingIsWritten() {
        board();

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of("Status", "Ready", "Estimate", "3"), null, List.of(), BOARD));

        assertThat(refused.reason())
                .as("a field the board lacks")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the field is named").isEqualTo("Estimate");
        assertThat(refused.reference()).as("no issue was made").isNull();
        assertNothingWritten();
    }

    @Test
    void anOptionTheBoardLacksIsRefusedBeforeAnythingIsWritten() {
        board();

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of("Status", "Someday"), null, List.of(), BOARD));

        assertThat(refused.field()).as("the field of the option is named").isEqualTo("Status");
        assertThat(refused.reference()).as("no issue was made").isNull();
        assertNothingWritten();
    }

    @Test
    void aFieldWithoutABoardIsSentAsTheOrganizationsIssueFieldByItsOptionsName() {
        rest.issueFieldsHeld.add(priority());

        writes.create(call, REPOSITORY, issue(Map.of("Priority", "High"), null, List.of(), null));

        assertThat(rest.issueRequests.get(0).issueFieldValues())
                .as("the issue is made with GitHub's own field set in the same request")
                .hasSize(1)
                .first()
                .satisfies(
                        value -> {
                            assertThat(value.fieldId()).as("the field's id").isEqualTo(5L);
                            assertThat(value.value()).as("the option's name").isEqualTo("High");
                        });
        assertThat(readBack).as("read back without a board").containsExactly("acme/app#41 none");
    }

    @Test
    void aFieldWithoutABoardThatTheOrganizationLacksIsRefusedBeforeAnythingIsWritten() {
        rest.issueFieldsHeld.add(priority());

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of("Effort", "High"), null, List.of(), null));

        assertThat(refused.field()).as("the field is named").isEqualTo("Effort");
        assertThat(rest.calls("createIssue")).as("nothing is made").isEmpty();
    }

    @Test
    void aParentGitHubDoesNotKnowIsNoSuchIssueBeforeAnythingIsWritten() {
        final ForgeIssuesRefused refused = refusal(issue(Map.of(), "acme/app#7", List.of(), null));

        assertThat(refused.reason())
                .as("a missing parent is named before the issue exists")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        assertNothingWritten();
    }

    @Test
    void aReadBackFailingAfterTheIssueExistsIsRefusedNamingTheIssueMade() {
        final IssueWrites failingRead =
                new IssueWrites(
                        new Pace(),
                        (asked, issue, board) -> {
                            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
                        });

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                failingRead.create(
                                        call, REPOSITORY, issue(Map.of(), null, List.of(), null)));

        assertThat(refused.field()).as("the step that failed").isEqualTo("read");
        assertThat(refused.reference())
                .as("the issue made, so the caller reads it rather than create a second")
                .isEqualTo("acme/app#41");
        assertThat(rest.calls("createIssue")).as("the issue is made once").hasSize(1);
    }

    @Test
    void aStepFailingAfterTheIssueExistsIsRefusedNamingTheStepAndTheIssueMade() {
        held(9);
        rest.failing.put(
                "addBlockedBy",
                GitHubException.of(FailureKind.UNAVAILABLE, "Service Unavailable", null));

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of(), null, List.of("acme/app#9"), null));

        assertThat(refused.reason())
                .as("the caller finishes the issue")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the step that failed").isEqualTo("blockedBy");
        assertThat(refused.reference())
                .as("the issue made, so no second one is made")
                .isEqualTo("acme/app#41");
        assertThat(refused.getCause()).as("GitHub's own failure is kept").isNotNull();
        assertThat(rest.calls("createIssue")).as("the issue is made once").hasSize(1);
        assertThat(rest.calls("addBlockedBy")).as("the failed step is not sent again").hasSize(1);
        assertThat(readBack).as("a refused create reads nothing back").isEmpty();
    }

    @Test
    void aBoardThatRefusesTheNewItemIsRefusedNamingTheBoardStepAndSetsNoField() {
        board();
        projects.refusingParts.add("addProjectItems");

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of("Status", "Ready"), null, List.of(), BOARD));

        assertThat(refused.field()).as("the step that failed").isEqualTo("board");
        assertThat(refused.reference()).as("the issue made").isEqualTo("acme/app#41");
        assertThat(projects.calls("setFieldValues"))
                .as("no field is set without an item")
                .isEmpty();
    }

    @Test
    void aCreateWhoseAnswerIsLostIsWriteOutcomeUnknownAndNotSentAgain() {
        held(9);
        rest.failing.put(
                "createIssue",
                GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "no answer", null));

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of(), null, List.of("acme/app#9"), null));

        assertThat(refused.reason())
                .as("GitHub may have made it, so the caller reads before it sends again")
                .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        assertThat(rest.calls("createIssue")).as("the create is sent once").hasSize(1);
        assertThat(rest.calls("addBlockedBy")).as("no step follows").isEmpty();
    }

    @Test
    void aCreateGitHubCouldNotBeReachedForIsWriteOutcomeUnknownAndNotSentAgain() {
        rest.failing.put(
                "createIssue",
                GitHubException.of(FailureKind.UNAVAILABLE, "Service Unavailable", null));

        final ForgeIssuesRefused refused = refusal(issue(Map.of(), null, List.of(), null));

        assertThat(refused.reason())
                .as("a failed answer to a sent create leaves its outcome unknown")
                .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        assertThat(rest.calls("createIssue")).as("the create is sent once").hasSize(1);
    }

    @Test
    void aCommentIsPostedOnceAndAnsweredWithItsId() {
        final IssueComment answered =
                writes.comment(call, new References.Issue("acme", "app", 41), "Looks done.");

        assertThat(rest.calls("createIssueComment"))
                .as("the comment is posted once, to the issue named")
                .containsExactly(
                        new FakeGitHub.Call(
                                "createIssueComment",
                                TOKEN,
                                "acme",
                                "app",
                                List.of(41L, "Looks done.")));
        assertThat(answered.id()).as("GitHub's id of the comment made").isEqualTo("7000");
        assertThat(answered.url())
                .as("GitHub's address of the comment made")
                .isEqualTo("https://github.com/acme/app/issues/41#issuecomment-7000");
    }

    @Test
    void aCommentWhoseAnswerIsLostIsWriteOutcomeUnknownAndNotSentAgain() {
        rest.failing.put(
                "createIssueComment",
                GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "no answer", null));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.comment(
                                        call, new References.Issue("acme", "app", 41), "Again."));

        assertThat(refused.reason())
                .as("a second comment would stand beside the first")
                .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        assertThat(rest.calls("createIssueComment")).as("sent once").hasSize(1);
    }

    @Test
    void commentsComeInPagesOfAHundredWithTheirAuthorAndUtcTime() {
        for (int index = 0; index < 101; index++) {
            rest.issueComments.add(comment(index, "comment " + index));
        }
        final References.Issue issue = new References.Issue("acme", "app", 41);

        final CommentPage first = writes.comments(call, issue, null);
        final CommentPage second = writes.comments(call, issue, first.cursor());

        assertThat(first.comments()).as("a page holds at most a hundred").hasSize(100);
        assertThat(first.cursor()).as("a page follows").isNotNull();
        assertThat(second.comments())
                .as("the rest, oldest first")
                .extracting(comment -> comment.body())
                .containsExactly("comment 100");
        assertThat(second.cursor()).as("the last page names no next").isNull();
        assertThat(first.comments().get(0).author()).as("the login").isEqualTo("ada");
        assertThat(first.comments().get(0).created())
                .as("GitHub's time in UTC, ending in Z")
                .isEqualTo("2026-03-04T03:06:07Z");
    }

    @Test
    void aPageOfLongCommentsEndsBelowOneMebibyteAndGoesOnWhereItStopped() {
        for (int index = 0; index < 3; index++) {
            rest.issueComments.add(comment(index, "x".repeat(400_000)));
        }
        final References.Issue issue = new References.Issue("acme", "app", 41);

        final CommentPage first = writes.comments(call, issue, null);
        final CommentPage second = writes.comments(call, issue, first.cursor());

        assertThat(first.comments())
                .as("a third comment would pass the page's bound of 1 MiB")
                .hasSize(2);
        assertThat(second.comments())
                .as("the next page starts with the comment left out")
                .extracting(comment -> comment.id())
                .containsExactly(String.valueOf(rest.issueComments.get(2).id()));
        assertThat(second.cursor()).as("nothing is left").isNull();
    }

    @Test
    void labelsAreReadToTheLastPage() {
        for (int index = 0; index < 150; index++) {
            rest.labelsHeld.add(label("label-" + index));
        }

        final List<IssueLabel> labels = writes.labels(call, REPOSITORY);

        assertThat(labels).as("every page, none left out").hasSize(150);
        assertThat(labels.get(149))
                .as("name, color and description")
                .isEqualTo(new IssueLabel("label-149", "ededed", "plain"));
        assertThat(rest.calls("labels")).as("two pages of a hundred").hasSize(2);
    }

    @Test
    void aLabelTheRepositoryHoldsAlreadyIsNotAddedAgain() {
        rest.labelsHeld.add(label("bug"));

        final boolean added = writes.addLabel(call, REPOSITORY, new IssueLabel("Bug", null, null));

        assertThat(added).as("GitHub holds the name in another case already").isFalse();
        assertThat(rest.labelsHeld).as("no second label").hasSize(1);
    }

    @Test
    void aNewLabelIsAdded() {
        final boolean added =
                writes.addLabel(call, REPOSITORY, new IssueLabel("ready", "0e8a16", "Ready"));

        assertThat(added).as("the label was made").isTrue();
        assertThat(rest.calls("createLabel").get(0).arguments())
                .as("its name, color and description are sent")
                .containsExactly("ready", "0e8a16", "Ready");
    }

    @Test
    void aCreateWithABoardSetsTheBoardsFieldsOnItsItemAndTheRestAsTheOrganizationsIssueFields() {
        board();
        rest.issueFieldsHeld.add(priority());

        writes.create(
                call,
                REPOSITORY,
                issue(Map.of("Status", "Ready", "Priority", "High"), null, List.of(), BOARD));

        assertThat(projects.calls("setFieldValues").get(0).arguments().get(1))
                .as("the field the board holds is set on the new item")
                .isEqualTo(
                        List.of(
                                GitHubGraphQl.FieldValue.option(
                                        "PVTI_I_41", "F_status", "O_ready")));
        assertThat(rest.issueRequests.get(0).issueFieldValues())
                .as("the field the board lacks is the organization's own, sent with the create")
                .singleElement()
                .satisfies(
                        value -> {
                            assertThat(value.fieldId()).as("the field's id").isEqualTo(5L);
                            assertThat(value.value()).as("the option's name").isEqualTo("High");
                        });
    }

    @Test
    void aCreateGitHubRefusesIsRefusedNamingTheCreateAndNoIssue() {
        final GitHubException invalid = GitHubException.refused(422, "Validation Failed");
        rest.failing.put("createIssue", invalid);

        final ForgeIssuesRefused refused = refusal(issue(Map.of(), null, List.of(), null));

        assertThat(refused.reason())
                .as("the repository exists; GitHub refused what was asked")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the write refused").isEqualTo("create");
        assertThat(refused.reference()).as("no issue was made").isNull();
        assertThat(refused.getCause()).as("GitHub's own failure is kept").isSameAs(invalid);
    }

    @Test
    void duplicateBlockersAreLinkedOnce() {
        held(9);

        writes.create(
                call, REPOSITORY, issue(Map.of(), null, List.of("acme/app#9", "acme/app#9"), null));

        assertThat(rest.calls("addBlockedBy"))
                .as("GitHub refuses a link it holds already, after the issue is made")
                .hasSize(1);
    }

    @Test
    void aReadBackFailingInAnyWayAfterTheIssueExistsIsRefusedNamingTheIssueMade() {
        final IllegalStateException broken = new IllegalStateException("an answer out of shape");
        final IssueWrites failingRead =
                new IssueWrites(
                        new Pace(),
                        (asked, issue, board) -> {
                            throw broken;
                        });

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                failingRead.create(
                                        call, REPOSITORY, issue(Map.of(), null, List.of(), null)));

        assertThat(refused.field()).as("the step that failed").isEqualTo("read");
        assertThat(refused.reference())
                .as("the issue made, so the caller reads it rather than create a second")
                .isEqualTo("acme/app#41");
        assertThat(refused.getCause()).as("the failure is kept").isSameAs(broken);
    }

    @Test
    void aParentThatIsAPullRequestIsNoSuchIssueBeforeAnythingIsWritten() {
        heldPull(7);

        final ForgeIssuesRefused refused = refusal(issue(Map.of(), "acme/app#7", List.of(), null));

        assertThat(refused.reason())
                .as("GitHub links no pull request as a parent")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        assertNothingWritten();
    }

    @Test
    void aBlockerThatIsAPullRequestIsNoSuchIssueBeforeAnythingIsWritten() {
        heldPull(9);

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of(), null, List.of("acme/app#9"), null));

        assertThat(refused.reason())
                .as("GitHub links no pull request as a blocker")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        assertNothingWritten();
    }

    @Test
    void aParentOfAnotherOwnerIsRefusedNamingTheParentBeforeAnythingIsWritten() {
        rest.issuesHeld.put("other/lib#7", Models.of(Issue.class, "id", 1007L, "number", 7));

        final ForgeIssuesRefused refused = refusal(issue(Map.of(), "other/lib#7", List.of(), null));

        assertThat(refused.reason())
                .as("GitHub links a sub-issue to a parent of the same owner only")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the parent is named").isEqualTo("parent");
        assertThat(refused.reference()).as("no issue was made").isNull();
        assertNothingWritten();
    }

    @Test
    void aBatchAnsweringFewerOutcomesThanSentIsRefusedNamingTheFieldsAndTheIssueMade() {
        board();
        projects.droppingLastFieldOutcome = true;

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of("Status", "Ready", "Size", "M"), null, List.of(), BOARD));

        assertThat(refused.field())
                .as("a value GitHub did not answer may not be saved")
                .isEqualTo("fields");
        assertThat(refused.reference()).as("the issue made").isEqualTo("acme/app#41");
        assertThat(readBack).as("a refused create reads nothing back").isEmpty();
    }

    @Test
    void aBoardNumberPastWhatGitHubNumbersIsNoSuchScopeBeforeAnythingIsRead() {
        final ForgeIssuesRefused refused =
                refusal(
                        issue(
                                Map.of(),
                                null,
                                List.of(),
                                "https://github.com/orgs/acme/projects/9999999999"));

        assertThat(refused.reason())
                .as("GitHub numbers its projects in an int")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        assertThat(projects.calls).as("nothing is asked of GitHub").isEmpty();
        assertNothingWritten();
    }

    @Test
    void aBoardWithoutAHostIsNoSuchScopeBeforeAnythingIsRead() {
        board();

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of(), null, List.of(), "https:///orgs/acme/projects/3"));

        assertThat(refused.reason())
                .as("an address without a host names no project")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        assertThat(projects.calls).as("nothing is asked of GitHub").isEmpty();
        assertNothingWritten();
    }

    @Test
    void aBoardWhoseFieldsNameAFurtherPageWithoutACursorIsUnreachableBeforeAnythingIsWritten() {
        projects.fieldPages.add(fields("PVT_1", new GitHubGraphQl.PageInfo(true, null)));

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of("Status", "Ready"), null, List.of(), BOARD));

        assertThat(refused.reason())
                .as("the fields on the unread page would be refused as missing")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
        assertNothingWritten();
    }

    @Test
    void aBoardAnsweredWithoutItsIdIsUnreachableBeforeAnythingIsWritten() {
        projects.fieldPages.add(fields(" ", new GitHubGraphQl.PageInfo(false, null)));

        final ForgeIssuesRefused refused =
                refusal(issue(Map.of("Status", "Ready"), null, List.of(), BOARD));

        assertThat(refused.reason())
                .as("no write could name the project")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
        assertNothingWritten();
    }

    @Test
    void aCommentGitHubRefusesIsRefusedNamingTheComment() {
        final GitHubException locked =
                GitHubException.refused(403, "Unable to create comment because issue is locked.");
        rest.failing.put("createIssueComment", locked);

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.comment(
                                        call, new References.Issue("acme", "app", 41), "Done."));

        assertThat(refused.reason())
                .as("the issue exists; GitHub refused the comment")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the write refused").isEqualTo("comment");
        assertThat(refused.reference()).as("no comment was made").isNull();
        assertThat(refused.getCause()).as("GitHub's own failure is kept").isSameAs(locked);
    }

    @Test
    void aCursorWhosePageNumberWouldPassAnIntIsNotOneThisAdapterAnswered() {
        final References.Issue issue = new References.Issue("acme", "app", 41);

        assertThatThrownBy(() -> writes.comments(call, issue, "214748364700"))
                .as("its page's number plus one would turn negative")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writes.comments(call, issue, "999999999999"))
                .as("its page's number passes an int")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(rest.calls("issueComments")).as("nothing is asked of GitHub").isEmpty();
    }

    @Test
    void aPageOfMoreThanAHundredCommentsIsUnreachable() {
        rest.commentsPerPage = 101;
        for (int index = 0; index < 101; index++) {
            rest.issueComments.add(comment(index, "comment " + index));
        }

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> writes.comments(call, new References.Issue("acme", "app", 41), null));

        assertThat(refused.reason())
                .as("no page holds more than a hundred, so the answer is out of shape")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void aCommentNoPageCanHoldAloneIsUnreachable() {
        rest.issueComments.add(comment(0, "x".repeat(IssueWrites.MOST_PAGE_BYTES)));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> writes.comments(call, new References.Issue("acme", "app", 41), null));

        assertThat(refused.reason())
                .as("an answer holding it would pass 1 MiB")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void aLabelColorGitHubDoesNotTakeIsRefusedBeforeAnythingIsSent() {
        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.addLabel(
                                        call,
                                        REPOSITORY,
                                        new IssueLabel("ready", "#0e8a16", "Ready")));

        assertThat(refused.reason())
                .as("GitHub takes six hex digits without a hash")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the color is named").isEqualTo("color");
        assertThat(rest.calls("createLabel")).as("nothing is sent").isEmpty();
    }

    @Test
    void aLabelGitHubRefusesForAnotherReasonThanItsNameIsRefusedNamingTheLabel() {
        final GitHubException invalid = GitHubException.refused(422, "Validation Failed");
        rest.failing.put("createLabel", invalid);

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.addLabel(
                                        call, REPOSITORY, new IssueLabel("ready", null, null)));

        assertThat(refused.reason())
                .as("the repository exists; GitHub refused the label")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the write refused").isEqualTo("label");
        assertThat(refused.getCause()).as("GitHub's own failure is kept").isSameAs(invalid);
    }

    @Test
    void aLabelReadThatFailsAfterGitHubRefusedTheLabelKeepsTheRefusalBesideIt() {
        rest.labelsHeld.add(label("bug"));
        rest.failing.put(
                "labels",
                GitHubException.of(
                        FailureKind.RATE_LIMITED, "rate limited", Duration.ofSeconds(30)));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> writes.addLabel(call, REPOSITORY, new IssueLabel("Bug", null, null)));

        assertThat(refused.reason())
                .as("the read that tells a held name from a bad one failed")
                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
        assertThat(refused.getSuppressed())
                .as("GitHub's refusal of the label is kept with its words")
                .singleElement()
                .isInstanceOfSatisfying(
                        GitHubException.class,
                        kept ->
                                assertThat(kept.status())
                                        .as("the refusal's status")
                                        .isEqualTo(422));
    }

    @Test
    void aHeldLabelIsDeletedByItsNameInAnyCase() {
        rest.labelsHeld.add(label("bug"));

        final boolean deleted = writes.deleteLabel(call, REPOSITORY, "Bug");

        assertThat(deleted).as("the label was deleted").isTrue();
        assertThat(rest.labelsHeld).as("the repository holds it no more").isEmpty();
        assertThat(rest.calls("deleteLabel")).as("sent once").hasSize(1);
    }

    @Test
    void aLabelTheRepositoryLacksIsNotDeleted() {
        rest.labelsHeld.add(label("bug"));

        final boolean deleted = writes.deleteLabel(call, REPOSITORY, "ready");

        assertThat(deleted).as("no label of that name").isFalse();
        assertThat(rest.labelsHeld).as("the other label stays").hasSize(1);
        assertThat(rest.calls("labels"))
                .as("the labels are read to tell a missing label from a missing repository")
                .isNotEmpty();
    }

    @Test
    void aDeleteInARepositoryGitHubDoesNotFindIsNoSuchScope() {
        final GitHubException missing =
                GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null);
        rest.failing.put("deleteLabel", missing);
        rest.failing.put("labels", missing);

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> writes.deleteLabel(call, REPOSITORY, "bug"));

        assertThat(refused.reason())
                .as("the repository is missing, not the label")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
    }

    @Test
    void aDeleteWhoseAnswerIsLostIsWriteOutcomeUnknownAndNotSentAgain() {
        rest.labelsHeld.add(label("bug"));
        rest.failing.put(
                "deleteLabel",
                GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "answer lost", null));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> writes.deleteLabel(call, REPOSITORY, "bug"));

        assertThat(refused.reason())
                .as("GitHub may have deleted it")
                .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        assertThat(rest.calls("deleteLabel")).as("sent once").hasSize(1);
    }

    @Test
    void anUpdateChangesOnlyTheFieldsGivenAndAnswersTheLabelAsGitHubHoldsIt() {
        rest.labelsHeld.add(label("bug"));

        final IssueLabel updated =
                writes.updateLabel(call, REPOSITORY, "BUG", new LabelChanges(null, "0e8a16", null));

        assertThat(updated)
                .as("name and description kept, color replaced")
                .isEqualTo(new IssueLabel("bug", "0e8a16", "plain"));
        assertThat(rest.calls("updateLabel").get(0).arguments())
                .as("the label's name, then new name, color and description sent")
                .containsExactly("BUG", null, "0e8a16", null);
    }

    @Test
    void anUpdateWithAnEmptyDescriptionClearsIt() {
        rest.labelsHeld.add(label("bug"));

        final IssueLabel updated =
                writes.updateLabel(call, REPOSITORY, "bug", new LabelChanges("defect", null, ""));

        assertThat(updated)
                .as("renamed, its description cleared")
                .isEqualTo(new IssueLabel("defect", "ededed", ""));
        assertThat(rest.calls("updateLabel").get(0).arguments())
                .as("an empty description is sent, not left out")
                .containsExactly("bug", "defect", null, "");
    }

    @Test
    void anUpdateOfALabelTheRepositoryLacksAnswersNone() {
        rest.labelsHeld.add(label("bug"));

        final IssueLabel updated =
                writes.updateLabel(
                        call, REPOSITORY, "ready", new LabelChanges(null, "0e8a16", null));

        assertThat(updated).as("no label of that name").isNull();
    }

    @Test
    void anUpdateInARepositoryGitHubDoesNotFindIsNoSuchScope() {
        final GitHubException missing =
                GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null);
        rest.failing.put("updateLabel", missing);
        rest.failing.put("labels", missing);

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.updateLabel(
                                        call,
                                        REPOSITORY,
                                        "bug",
                                        new LabelChanges(null, "0e8a16", null)));

        assertThat(refused.reason())
                .as("the repository is missing, not the label")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
    }

    @Test
    void aNewNameAnotherLabelHoldsIsRefusedNamingTheName() {
        rest.labelsHeld.add(label("bug"));
        rest.labelsHeld.add(label("defect"));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.updateLabel(
                                        call,
                                        REPOSITORY,
                                        "bug",
                                        new LabelChanges("Defect", null, null)));

        assertThat(refused.reason())
                .as("the scope holds that name already")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the new name is named").isEqualTo("name");
        assertThat(refused.reference()).as("no reference").isNull();
    }

    @Test
    void anUpdateGitHubRefusesForAnotherReasonIsRefusedNamingTheLabel() {
        rest.labelsHeld.add(label("bug"));
        final GitHubException invalid = GitHubException.refused(422, "Validation Failed");
        rest.failing.put("updateLabel", invalid);

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.updateLabel(
                                        call,
                                        REPOSITORY,
                                        "bug",
                                        new LabelChanges("ready", null, null)));

        assertThat(refused.reason())
                .as("the label is there and its new name free; GitHub refused the write")
                .isEqualTo(ForgeIssuesRefused.Reason.REFUSED);
        assertThat(refused.field()).as("the write refused").isEqualTo("label");
        assertThat(refused.getCause()).as("GitHub's own failure is kept").isSameAs(invalid);
    }

    @Test
    void anUpdatedColorGitHubDoesNotTakeIsRefusedBeforeAnythingIsSent() {
        rest.labelsHeld.add(label("bug"));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.updateLabel(
                                        call,
                                        REPOSITORY,
                                        "bug",
                                        new LabelChanges(null, "#0e8a16", null)));

        assertThat(refused.field()).as("the color is named").isEqualTo("color");
        assertThat(rest.calls("updateLabel")).as("nothing is sent").isEmpty();
    }

    @Test
    void aRenameInAnotherCaseOfTheSameLabelIsMade() {
        rest.labelsHeld.add(label("bug"));

        final IssueLabel updated =
                writes.updateLabel(call, REPOSITORY, "bug", new LabelChanges("Bug", null, null));

        assertThat(updated).as("renamed").isEqualTo(new IssueLabel("Bug", "ededed", "plain"));
    }

    @Test
    void aRenameInAnotherCaseGitHubRefusesIsRefusedNamingTheLabelNotTheName() {
        rest.labelsHeld.add(label("bug"));
        rest.failing.put("updateLabel", GitHubException.refused(422, "Validation Failed"));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.updateLabel(
                                        call,
                                        REPOSITORY,
                                        "bug",
                                        new LabelChanges("Bug", null, null)));

        assertThat(refused.field())
                .as("the label itself holds that name; no other one does")
                .isEqualTo("label");
    }

    @Test
    void aLabelReadThatFailsAfterADeleteWasNotFoundKeepsGitHubsAnswerBesideIt() {
        rest.failing.put(
                "deleteLabel", GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null));
        rest.failing.put(
                "labels",
                GitHubException.of(
                        FailureKind.RATE_LIMITED, "rate limited", Duration.ofSeconds(30)));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> writes.deleteLabel(call, REPOSITORY, "bug"));

        assertThat(refused.reason())
                .as("the read that tells a missing label from a missing repository failed")
                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
        assertThat(refused.getSuppressed())
                .as("GitHub's answer to the delete is kept")
                .singleElement()
                .isInstanceOfSatisfying(
                        GitHubException.class,
                        kept ->
                                assertThat(kept.kind())
                                        .as("its kind")
                                        .isEqualTo(FailureKind.NOT_FOUND));
    }

    @Test
    void aLabelReadThatFailsAfterAnUpdateWasRefusedKeepsGitHubsAnswerBesideIt() {
        rest.labelsHeld.add(label("bug"));
        rest.failing.put("updateLabel", GitHubException.refused(422, "Validation Failed"));
        rest.failing.put(
                "labels",
                GitHubException.of(
                        FailureKind.RATE_LIMITED, "rate limited", Duration.ofSeconds(30)));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.updateLabel(
                                        call,
                                        REPOSITORY,
                                        "bug",
                                        new LabelChanges("defect", null, null)));

        assertThat(refused.reason())
                .as("the read that tells a taken name from another refusal failed")
                .isEqualTo(ForgeIssuesRefused.Reason.RATE_LIMITED);
        assertThat(refused.getSuppressed())
                .as("GitHub's refusal of the update is kept")
                .singleElement()
                .isInstanceOfSatisfying(
                        GitHubException.class,
                        kept -> assertThat(kept.status()).as("its status").isEqualTo(422));
    }

    @Test
    void anUpdateWhoseAnswerIsLostIsWriteOutcomeUnknownAndNotSentAgain() {
        rest.labelsHeld.add(label("bug"));
        rest.failing.put(
                "updateLabel",
                GitHubException.of(FailureKind.WRITE_OUTCOME_UNKNOWN, "answer lost", null));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () ->
                                writes.updateLabel(
                                        call,
                                        REPOSITORY,
                                        "bug",
                                        new LabelChanges(null, "0e8a16", null)));

        assertThat(refused.reason())
                .as("GitHub may have updated it")
                .isEqualTo(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
        assertThat(rest.calls("updateLabel")).as("sent once").hasSize(1);
        assertThat(rest.calls("labels")).as("nothing read after").isEmpty();
    }

    private ForgeIssuesRefused refusal(final NewIssue issue) {
        return catchThrowableOfType(
                ForgeIssuesRefused.class, () -> writes.create(call, REPOSITORY, issue));
    }

    private void assertNothingWritten() {
        assertThat(rest.calls("createIssue")).as("no issue is made").isEmpty();
        assertThat(projects.calls("addProjectItems")).as("nothing is placed").isEmpty();
    }

    private void held(final int number) {
        rest.issuesHeld.put(
                "acme/app#" + number,
                Models.of(Issue.class, "id", 1000L + number, "number", number));
    }

    private void heldPull(final int number) {
        rest.issuesHeld.put(
                "acme/app#" + number,
                Models.of(
                        Issue.class,
                        "id",
                        1000L + number,
                        "number",
                        number,
                        "pullRequest",
                        Models.of(IssuePullRequest.class)));
    }

    private void board() {
        projects.fieldPages.add(fields("PVT_1", new GitHubGraphQl.PageInfo(false, null)));
    }

    private static GitHubGraphQl.ProjectFields fields(
            final String projectId, final GitHubGraphQl.PageInfo pageInfo) {
        return new GitHubGraphQl.ProjectFields(
                projectId,
                "Board",
                Instant.parse("2026-01-01T00:00:00Z"),
                List.of(
                        new GitHubGraphQl.ProjectField(
                                "F_status",
                                "Status",
                                "SINGLE_SELECT",
                                List.of(
                                        new GitHubGraphQl.FieldOption(
                                                "O_ready", "Ready", null, null)),
                                11),
                        new GitHubGraphQl.ProjectField("F_size", "Size", "TEXT", List.of(), 12)),
                pageInfo,
                new GraphQlCost(1, 4999, Instant.parse("2026-01-01T01:00:00Z")));
    }

    private static IssueField priority() {
        return Models.of(
                IssueField.class,
                "id",
                5L,
                "name",
                "Priority",
                "dataType",
                IssueField.DataTypeEnum.SINGLE_SELECT,
                "options",
                List.of(Models.of(IssueFieldOptionsInner.class, "id", 51L, "name", "High")));
    }

    private static org.fuin.porelo.forge.github.model.IssueComment comment(
            final int index, final String body) {
        return Models.of(
                org.fuin.porelo.forge.github.model.IssueComment.class,
                "id",
                9000L + index,
                "body",
                body,
                "user",
                Models.of(SimpleUser.class, "login", "ada"),
                "createdAt",
                OffsetDateTime.of(2026, 3, 4, 5, 6, 7, 120_000_000, ZoneOffset.ofHours(2)));
    }

    private static Label label(final String name) {
        return Models.of(Label.class, "name", name, "color", "ededed", "description", "plain");
    }

    private static NewIssue issue(
            final Map<String, String> fields,
            final @Nullable String parent,
            final List<String> blockedBy,
            final @Nullable String board) {
        return new NewIssue(
                "Title",
                "Body",
                "Task",
                List.of("bug"),
                List.of("ada"),
                fields,
                parent,
                blockedBy,
                board);
    }

    private static TrackerIssue tracked(final References.Issue issue) {
        return new TrackerIssue(
                issue.reference(),
                WEB + issue.owner() + "/" + issue.repository() + "/issues/" + issue.number(),
                "Title",
                "Body",
                "open",
                List.of(),
                null,
                List.of(),
                List.of(),
                Map.of(),
                null,
                List.of(),
                List.of(),
                "v1",
                "2026-01-01T00:00:00Z",
                null,
                null,
                null,
                null,
                Map.of(),
                WEB + issue.owner() + "/" + issue.repository(),
                issue.number());
    }
}
