package org.fuin.porelo.build.github.review;

import org.fuin.porelo.build.review.CloseComment;
import org.fuin.porelo.build.review.PullRequestsFailure;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.IssueComment;
import org.fuin.porelo.forge.github.model.IssuesUpdateCommentRequest;

/**
 * The comment a pull request gets before it is closed: posted once, so a close asked again after a
 * lost answer does not say it twice.
 */
final class GitHubCloseComment {

    private GitHubCloseComment() {}

    /**
     * Posts the comment unless the account the token stands for already posted the same body.
     *
     * @param client The REST client.
     * @param token The token lent for this call.
     * @param at The pull request.
     * @param body The body, as {@link CloseComment#body} made it.
     * @throws PullRequestsFailure When the comments cannot be read to their end or the post fails;
     *     a post whose answer was lost is {@code WriteOutcomeUnknown}.
     */
    static void post(GitHub client, String token, PullRequestFacts.Address at, String body) {
        try {
            final String login = GitHubFork.login(client, token);
            for (int page = 1; page <= ConversationSource.PAGE_LIMIT; page++) {
                final Page<IssueComment> read =
                        client.issueComments(
                                token,
                                at.owner(),
                                at.repo(),
                                at.number(),
                                null,
                                page,
                                ConversationSource.PER_PAGE);
                for (final IssueComment comment : read.items()) {
                    if (CloseComment.saidBy(
                            login,
                            comment.user() == null ? null : comment.user().login(),
                            comment.body(),
                            body)) {
                        return;
                    }
                }
                if (!read.more()) {
                    send(client, token, at, body);
                    return;
                }
            }
        } catch (GitHubException ex) {
            throw PullRequestsFailure.of(
                    "GitHub",
                    ex.kind().name(),
                    ex.delay(),
                    false,
                    PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST,
                    ex);
        }
        throw new PullRequestsFailure(
                PullRequestsFailure.Kind.FAILED,
                "too many comments to tell whether the pull request already has this one");
    }

    private static void send(
            GitHub client, String token, PullRequestFacts.Address at, String body) {
        try {
            client.createIssueComment(
                    token,
                    at.owner(),
                    at.repo(),
                    at.number(),
                    new IssuesUpdateCommentRequest(body));
        } catch (GitHubException ex) {
            throw PullRequestsFailure.of(
                    "GitHub",
                    ex.kind().name(),
                    ex.delay(),
                    true,
                    PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST,
                    ex);
        }
    }
}
