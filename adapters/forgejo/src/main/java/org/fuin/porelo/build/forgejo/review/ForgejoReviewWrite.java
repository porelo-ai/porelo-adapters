package org.fuin.porelo.build.forgejo.review;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.review.ReviewRefusal;
import org.fuin.porelo.build.review.Submission;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.CreatePullReviewComment;
import org.fuin.porelo.forge.forgejo.model.CreatePullReviewOptions;
import org.fuin.porelo.forge.forgejo.model.PullReview;
import org.fuin.porelo.forge.forgejo.model.PullReviewComment;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/** Turns a released submission into one Forgejo review containing one comment on lines. */
public final class ForgejoReviewWrite {

    private static final String ID_UNREAD = "The comment was written but its id could not be read";

    /**
     * The first major version of Forgejo that keeps every line of a comment; an older one takes the
     * comment and keeps its first line alone, without a word.
     */
    private static final int LINES_SINCE = 16;

    private static final Pattern VERSION = Pattern.compile("([0-9]{1,4})\\..*");

    private ForgejoReviewWrite() {}

    /**
     * The one create call a submission becomes.
     *
     * @param review The review containing the line comment.
     * @param body The comment's body as the forge receives it.
     * @param onSeveralLines Whether the comment is on more than one line.
     */
    public record Call(CreatePullReviewOptions review, String body, boolean onSeveralLines) {}

    /**
     * Refuses a comment on several lines, before it is written, for an instance not known to keep
     * them. A comment on one line asks the instance nothing.
     *
     * @param client The instance's Forgejo client.
     * @param token The token lent for this call.
     * @param call What {@link #render} gave.
     * @throws ReviewRefusal If the instance is older, or answers no version.
     * @throws ForgejoException If the version was not answered for now, so asking again may do.
     */
    public static void requireLinesKept(Forgejo client, String token, Call call) {
        if (call.onSeveralLines() && !keepsLines(client, token)) {
            throw new ReviewRefusal(
                    ReviewRefusal.Reason.NOT_SUPPORTED,
                    "Forgejo comments on several lines from version " + LINES_SINCE + " on",
                    "region");
        }
    }

    private static boolean keepsLines(Forgejo client, String token) {
        final @Nullable String version;
        try {
            version = client.version(token).version();
        } catch (ForgejoException ex) {
            return switch (ex.kind()) {
                case MALFORMED, NOT_FOUND, REFUSED -> false;
                case CREDENTIAL_REFUSED, RATE_LIMITED, UNAVAILABLE, WRITE_OUTCOME_UNKNOWN ->
                        throw ex;
            };
        }
        final Matcher major = VERSION.matcher(version == null ? "" : version);
        return major.matches() && Integer.parseInt(major.group(1)) >= LINES_SINCE;
    }

    /**
     * Renders the submission's one result on the pinned commit.
     *
     * @param result The result, already held to profile 2's submission form.
     * @param commit The pinned commit.
     * @return The create call.
     * @throws ReviewRefusal If the result cannot be carried by Forgejo.
     * @throws FunctionNotSupported For a reply, since Forgejo has none to a review comment.
     */
    public static Call render(JsonNode result, String commit) {
        final Submission.Write write = Submission.read(result, false);
        if (write instanceof Submission.Reply) {
            // Forgejo has no reply to a review comment: the function comment is not served.
            throw new FunctionNotSupported("comment");
        }
        final Submission.Line line = (Submission.Line) write;
        final CreatePullReviewComment comment =
                new CreatePullReviewComment(
                        line.body(),
                        (long) line.end() - line.start(),
                        line.newSide() ? (long) line.start() : 0L,
                        line.newSide() ? 0L : (long) line.start(),
                        line.path());
        return new Call(
                new CreatePullReviewOptions("", List.of(comment), commit, "COMMENT"),
                line.body(),
                line.end() > line.start());
    }

    /**
     * Creates once, then reads the created review's single comment to learn its thread id.
     *
     * @param client The instance's Forgejo client.
     * @param token The token lent for this call.
     * @param owner The repository's owner.
     * @param repo The repository's name.
     * @param index The pull request's number.
     * @param call What {@link #render} gave.
     * @return The new comment's id as a decimal string.
     * @throws IllegalStateException If the comment was written but its id could not be read.
     */
    public static String send(
            Forgejo client, String token, String owner, String repo, long index, Call call) {
        final PullReview review = client.createReview(token, owner, repo, index, call.review());
        final Long reviewId = review.id();
        if (reviewId == null || reviewId < 1) {
            throw new IllegalStateException(ID_UNREAD);
        }
        final List<PullReviewComment> comments;
        try {
            comments = client.reviewComments(token, owner, repo, index, reviewId);
        } catch (RuntimeException ex) {
            // Repeating the create after a failed read would write the released comment twice.
            throw new IllegalStateException(ID_UNREAD, ex);
        }
        if (comments.size() != 1) {
            throw new IllegalStateException(ID_UNREAD);
        }
        final Long commentId = comments.getFirst().id();
        if (commentId == null || commentId < 1) {
            throw new IllegalStateException(ID_UNREAD);
        }
        return commentId.toString();
    }
}
