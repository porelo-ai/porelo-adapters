package org.fuin.porelo.build.review;

/**
 * The text rules of a pull request's description, the same as those of a posted document's
 * messages: no refused character, no HTML, autolink or character reference, within the body limit,
 * and a mention in text a code span, so it notifies no one.
 */
public final class PullBody {

    private PullBody() {}

    /**
     * Turns a description into the body a forge receives.
     *
     * @param text The description as Markdown, braces literal.
     * @return The body.
     * @throws ReviewRefusal {@code UnsafeText} for a refused character, {@code ProfileViolation}
     *     for markup, {@code TooLarge} over the body limit.
     */
    public static String of(String text) {
        return ForgeMarkdown.fromPlain(text.replace("\r\n", "\n").replace('\r', '\n'));
    }
}
