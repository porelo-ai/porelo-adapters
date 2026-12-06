package org.fuin.porelo.build.review;

/** The size limits of the text of Porelo's review profile. */
public final class ReviewText {

    /**
     * The most Unicode scalar values a body as the forge holds it, braces single, may have:
     * Review2's limit for a pull request's body, a close's comment and each message of a posted
     * document, which is GitHub's own maximum.
     */
    public static final int BODY_LIMIT = 65_536;

    /** A display name, at most this many Unicode scalar values. */
    public static final int DISPLAY_NAME_LIMIT = 128;

    private ReviewText() {}
}
