package org.fuin.porelo.build.github.issues;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * Reads one issue with its fields: REST for what only it says (the address, assignees, the author
 * and the issue's own field values), GraphQL for its labels, sub-issues, blockers, parent and its
 * item's values on the board, every list read whole.
 */
final class IssueReads {

    private final Pace pace;

    IssueReads(final Pace pace) {
        this.pace = pace;
    }

    /**
     * Reads one issue.
     *
     * @param call The call.
     * @param issue The issue.
     * @param board The project whose item values join its fields, or null for its own fields only.
     * @return The issue as GitHub holds it now.
     * @throws ForgeIssuesRefused NoSuchIssue for an issue GitHub does not show, NoSuchScope for a
     *     board it does not show, or the error a failure of GitHub's names.
     */
    TrackerIssue issue(
            final IssueCall call,
            final References.Issue issue,
            final References.@Nullable Project board) {
        final ForgeIssuesRefused.Reason missing = ForgeIssuesRefused.Reason.NO_SUCH_ISSUE;
        final Issue rest =
                IssueLists.read(
                        call,
                        pace,
                        () ->
                                call.rest()
                                        .issue(
                                                call.token(),
                                                issue.owner(),
                                                issue.repository(),
                                                issue.number()),
                        missing);
        if (rest.pullRequest() != null) {
            // GitHub numbers pull requests among issues; a pull request is no issue here.
            throw new ForgeIssuesRefused(missing);
        }
        final IssueAnswers.Board fields =
                board == null
                        ? null
                        : IssueAnswers.Board.of(ProjectFieldsRead.read(call, board, pace));
        final String projectId = fields == null ? IssueLists.NO_PROJECT : fields.projectId();
        final Map<String, GitHubGraphQl.@Nullable IssueOnBoard> read =
                IssueLists.byId(call, pace, List.of(rest.nodeId()), projectId, missing);
        final GitHubGraphQl.IssueOnBoard on = read.get(rest.nodeId());
        if (on == null) {
            throw new ForgeIssuesRefused(missing);
        }
        final Boolean archived = fields == null || on.itemId() == null ? null : on.archived();
        final IssueAnswers.Whole whole =
                IssueLists.whole(
                                call,
                                pace,
                                List.of(IssueLists.Read.of(on, archived)),
                                projectId,
                                missing)
                        .get(0);
        return IssueAnswers.answer(call.web(), whole, fields, IssueAnswers.Rest.of(rest));
    }
}
