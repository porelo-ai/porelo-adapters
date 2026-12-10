package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.Label;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.CommentPage;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.IssueLabel;
import org.junit.jupiter.api.Test;

class CommentReadsTest {

    private static final String WEB = "https://github.com/";

    private static final String TOKEN = "token-lent-for-the-test";

    private static final References.Repository REPOSITORY =
            new References.Repository("acme", "app");

    private final FakeGitHub rest = new FakeGitHub(WEB);

    private final FakeGitHubProjects projects = new FakeGitHubProjects(rest.guard);

    private final IssueCall call =
            new IssueCall(WEB, TOKEN, rest, projects, Instant.now().plusSeconds(60));

    private final CommentReads reads = new CommentReads(new Pace());

    @Test
    void commentsComeInPagesOfAHundredWithTheirAuthorAndUtcTime() {
        for (int index = 0; index < 101; index++) {
            rest.issueComments.add(comment(index, "comment " + index));
        }
        final References.Issue issue = new References.Issue("acme", "app", 41);

        final CommentPage first = reads.comments(call, issue, null);
        final CommentPage second = reads.comments(call, issue, first.cursor());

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

        final CommentPage first = reads.comments(call, issue, null);
        final CommentPage second = reads.comments(call, issue, first.cursor());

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

        final List<IssueLabel> labels = reads.labels(call, REPOSITORY);

        assertThat(labels).as("every page, none left out").hasSize(150);
        assertThat(labels.get(149))
                .as("name, color and description")
                .isEqualTo(new IssueLabel("label-149", "ededed", "plain"));
        assertThat(rest.calls("labels")).as("two pages of a hundred").hasSize(2);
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
                        () -> reads.comments(call, new References.Issue("acme", "app", 41), null));

        assertThat(refused.reason())
                .as("no page holds more than a hundred, so the answer is out of shape")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void aCommentNoPageCanHoldAloneIsUnreachable() {
        rest.issueComments.add(comment(0, "x".repeat(CommentReads.MOST_PAGE_BYTES)));

        final ForgeIssuesRefused refused =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> reads.comments(call, new References.Issue("acme", "app", 41), null));

        assertThat(refused.reason())
                .as("an answer holding it would pass 1 MiB")
                .isEqualTo(ForgeIssuesRefused.Reason.UNREACHABLE);
    }

    @Test
    void aCursorWhosePageNumberWouldPassAnIntIsNotOneThisAdapterAnswered() {
        // Harm: a forged cursor turns into a negative or wrapped page GitHub is asked for.
        final References.Issue issue = new References.Issue("acme", "app", 41);

        assertThatThrownBy(() -> reads.comments(call, issue, "214748364700"))
                .as("its page's number plus one would turn negative")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reads.comments(call, issue, "999999999999"))
                .as("its page's number passes an int")
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(rest.calls("issueComments")).as("nothing is asked of GitHub").isEmpty();
    }

    @Test
    void anIssueAndARepositoryGitHubDoesNotShowAreAnsweredAsSuch() {
        // Harm: a missing issue or repository answered as an outage, retried for good.
        final GitHubException missing =
                GitHubException.of(FailureKind.NOT_FOUND, "Not Found", null);
        rest.failing.put("issueComments", missing);
        rest.failing.put("labels", missing);

        final ForgeIssuesRefused issue =
                catchThrowableOfType(
                        ForgeIssuesRefused.class,
                        () -> reads.comments(call, new References.Issue("acme", "app", 41), null));
        final ForgeIssuesRefused scope =
                catchThrowableOfType(
                        ForgeIssuesRefused.class, () -> reads.labels(call, REPOSITORY));

        assertThat(issue.reason())
                .as("the issue's comments: no such issue")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        assertThat(scope.reason())
                .as("the repository's labels: no such scope")
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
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
}
