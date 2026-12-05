package org.fuin.porelo.build.review;

import org.jspecify.annotations.Nullable;

/**
 * What the two forges share about the comment a pull request gets before it is closed: the text
 * rules, which a blank comment does not need, and when an account has said it already.
 */
public final class CloseComment {

    private CloseComment() {}

    /**
     * Holds a comment to the text rules of a posted document; a blank one is none, as a blank body
     * is.
     *
     * @param comment The comment as written, or {@code null}.
     * @return The body the forge receives, or {@code null} for nothing to say.
     * @throws ReviewRefusal When a rule refuses it.
     */
    public static @Nullable String body(@Nullable String comment) {
        return comment == null || comment.isBlank() ? null : PullBody.of(comment);
    }

    /**
     * Whether a comment already on the pull request is the one wanted, said by the account.
     *
     * @param login The login of the account the token stands for.
     * @param author The login of the comment's author, or {@code null}.
     * @param posted The comment's text, or {@code null}.
     * @param wanted The body to say, as {@link #body} made it.
     * @return Whether the same account said the same words, line breaks as sent or as CRLF.
     */
    public static boolean saidBy(
            String login, @Nullable String author, @Nullable String posted, String wanted) {
        return author != null
                && login.equalsIgnoreCase(author)
                && posted != null
                && unified(wanted).equals(unified(posted));
    }

    private static String unified(String text) {
        return text.replace("\r\n", "\n").strip();
    }
}
