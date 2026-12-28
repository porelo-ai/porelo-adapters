package org.fuin.porelo.build.forgejo.review;

import java.util.List;
import org.fuin.porelo.build.review.CloseComment;
import org.fuin.porelo.build.review.PullRequestsFailure;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.Comment;
import org.fuin.porelo.forge.forgejo.model.CreateIssueCommentOption;
import org.fuin.porelo.forge.forgejo.model.User;

/**
 * The comment a pull request gets before it is closed: posted once, so a close asked again after a
 * lost answer does not say it twice.
 */
final class ForgejoCloseComment {

    private ForgejoCloseComment() {}

    /**
     * Posts the comment unless the account the token stands for already posted the same body.
     *
     * @param client The Forgejo client.
     * @param token The token lent for this call.
     * @param at The pull request.
     * @param body The body, as {@link CloseComment#body} made it.
     * @throws PullRequestsFailure When the comments cannot be read or the post fails; a post whose
     *     answer was lost is {@code WriteOutcomeUnknown}.
     */
    static void post(Forgejo client, String token, ForgejoReviewReader.Address at, String body) {
        try {
            final String login = ForgejoPullRequests.login(client, token);
            final List<Comment> said =
                    client.issueComments(token, at.owner(), at.repo(), at.number(), null);
            for (final Comment comment : said) {
                final User user = comment.user();
                if (CloseComment.saidBy(
                        login, user == null ? null : user.login(), comment.body(), body)) {
                    return;
                }
            }
        } catch (ForgejoException ex) {
            throw PullRequestsFailure.of(
                    "Forgejo",
                    ex.kind().name(),
                    ex.delay(),
                    false,
                    PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST,
                    ex);
        }
        try {
            client.createIssueComment(
                    token,
                    at.owner(),
                    at.repo(),
                    at.number(),
                    new CreateIssueCommentOption(body, null));
        } catch (ForgejoException ex) {
            throw PullRequestsFailure.of(
                    "Forgejo",
                    ex.kind().name(),
                    ex.delay(),
                    true,
                    PullRequestsFailure.Kind.NO_SUCH_PULL_REQUEST,
                    ex);
        }
    }
}
