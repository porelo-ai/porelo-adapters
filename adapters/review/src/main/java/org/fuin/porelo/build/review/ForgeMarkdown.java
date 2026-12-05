package org.fuin.porelo.build.review;

import java.util.ArrayList;
import java.util.List;
import org.commonmark.ext.footnotes.FootnotesExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.Document;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;

/**
 * What a profile message becomes on a write: the body a forge receives. What is code, HTML or text
 * is the CommonMark parser's answer, with GitHub's tables, never a guess of this class.
 */
final class ForgeMarkdown {

    /** GitHub's comments render tables and footnotes beside CommonMark; the parser is immutable. */
    private static final Parser PARSER =
            Parser.builder()
                    .extensions(List.of(TablesExtension.create(), FootnotesExtension.create()))
                    .includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES)
                    .build();

    private ForgeMarkdown() {}

    /**
     * Reads a result's message text as the profile writes it, SARIF's backslash escapes undone, and
     * turns it into the body a forge receives.
     *
     * @param written The {@code message.text} of a result.
     * @return The body.
     * @throws ReviewRefusal {@code ProfileViolation} for a backslash that escapes no backslash or
     *     bracket, and every refusal of {@link #toForge}.
     */
    static String fromProfile(String written) {
        final StringBuilder plain = new StringBuilder(written.length());
        for (int i = 0; i < written.length(); i++) {
            final char c = written.charAt(i);
            if (c == '\\') {
                final char next = i + 1 < written.length() ? written.charAt(i + 1) : 0;
                if (next != '\\' && next != '[' && next != ']') {
                    throw MarkupGuard.violation(
                            "a backslash at " + i + " escapes no backslash or bracket");
                }
                plain.append(next);
                i++;
            } else {
                plain.append(c);
            }
        }
        // toForge reads braces doubled, as the profile writes them, and undoes that too.
        return toForge(plain.toString());
    }

    /**
     * Turns a message's text back into the body a forge receives: doubled braces are undone and a
     * mention in text becomes a code span, so it notifies no one. HTML, an autolink, a character
     * reference in text and a {@code suggestion} fence are refused, and the body is parsed once
     * more to see that no mention is left.
     *
     * @param message The message text, braces doubled.
     * @return The body.
     * @throws ReviewRefusal {@code UnsafeText} for a refused character, {@code ProfileViolation}
     *     for a single brace or markup, {@code TooLarge} over the body limit.
     */
    static String toForge(String message) {
        final String refused = RefusedCharacters.find(message);
        if (refused != null) {
            throw new ReviewRefusal(ReviewRefusal.Reason.UNSAFE_TEXT, refused, "message.text");
        }
        return guarded(undoubleBraces(message));
    }

    /**
     * Turns a text a person or an agent wrote as the forge's own Markdown, braces single, into the
     * body a forge receives, under the same rules as {@link #toForge}.
     *
     * @param text The text.
     * @return The body.
     * @throws ReviewRefusal {@code UnsafeText} for a refused character, {@code ProfileViolation}
     *     for markup, {@code TooLarge} over the body limit.
     */
    static String fromPlain(String text) {
        final String refused = RefusedCharacters.find(text);
        if (refused != null) {
            throw new ReviewRefusal(ReviewRefusal.Reason.UNSAFE_TEXT, refused, "message.text");
        }
        return guarded(text);
    }

    private static String guarded(String body) {
        if (overLimit(body)) {
            throw tooLarge("over " + ReviewText.BODY_LIMIT + " characters");
        }
        final List<int[]> text = new ArrayList<>();
        MarkupGuard.refuseMarkup(parse(body), body, text);
        // Longer than every backtick run of the body, so no stray backtick pairs with it.
        final String marks = "`".repeat(MarkdownFences.longestBacktickRun(body) + 1);
        final List<SourceSpans.Edit> edits = new ArrayList<>();
        for (final int[] range : SourceSpans.merged(text)) {
            MentionEscaper.escapeMentions(body, range[0], range[1], marks, edits);
        }
        final String out = SourceSpans.apply(body, edits);
        if (overLimit(out)) {
            throw tooLarge(
                    "over "
                            + ReviewText.BODY_LIMIT
                            + " characters once its mentions are code spans");
        }
        if (MentionEscaper.leftMention(parse(out))) {
            throw MarkupGuard.violation("a mention that a code span cannot hold");
        }
        return out;
    }

    /** Parses a text as GitHub renders it, with source spans of blocks and inlines. */
    static Document parse(String text) {
        return (Document) PARSER.parse(text);
    }

    private static boolean overLimit(String body) {
        return body.codePointCount(0, body.length()) > ReviewText.BODY_LIMIT;
    }

    private static ReviewRefusal tooLarge(String detail) {
        return new ReviewRefusal(ReviewRefusal.Reason.TOO_LARGE, detail, "message.text");
    }

    private static String undoubleBraces(String message) {
        final StringBuilder out = new StringBuilder(message.length());
        for (int i = 0; i < message.length(); i++) {
            final char c = message.charAt(i);
            if (c == '{' || c == '}') {
                if (i + 1 >= message.length() || message.charAt(i + 1) != c) {
                    throw MarkupGuard.violation(
                            "a single brace at " + i + "; a literal brace is written doubled");
                }
                i++;
            }
            out.append(c);
        }
        return out.toString();
    }
}
