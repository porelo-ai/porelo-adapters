package org.fuin.porelo.build.review;

/** The size limits of the text of Porelo's review profile. */
public final class ReviewText {

    /** A body as the forge holds it, braces single: at most GitHub's most characters. */
    public static final int BODY_LIMIT = 65_536;

    /** A display name, at most this many Unicode scalar values. */
    public static final int DISPLAY_NAME_LIMIT = 128;

    private ReviewText() {}
}
