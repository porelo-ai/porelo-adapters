package org.fuin.porelo.build.review;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.commonmark.ext.footnotes.FootnotesExtension;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.Node;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.fuin.porelo.build.api.review.ProfileCheck;
import org.jspecify.annotations.Nullable;

/** Code fences of a Markdown text: finding them, and building the one a fix is shown in. */
final class MarkdownFences {

    private static final int FIX_BYTES = ProfileCheck.MAX_TEXT_BYTES;

    private static final int FIX_EXTRA_LINES = ProfileCheck.EXTRA_REPLACEMENT_LINES;

    private static final int FIX_LINE = ProfileCheck.MAX_REPLACEMENT_LINE;

    /** Blocks alone: a fence needs no inline parse, whose cost grows with the square of "<". */
    private static final Parser BLOCKS =
            Parser.builder()
                    .extensions(List.of(TablesExtension.create(), FootnotesExtension.create()))
                    .includeSourceSpans(IncludeSourceSpans.BLOCKS)
                    .inlineParserFactory(context -> (lines, node) -> {})
                    .build();

    private MarkdownFences() {}

    /**
     * Finds the fenced code blocks that stand in the document itself, not inside another block.
     *
     * @param text Markdown, line ends {@code \n}.
     * @return Each block's start and end in the text, from its opening line to its closing one.
     */
    static List<int[]> fences(String text) {
        final List<int[]> out = new ArrayList<>();
        final Node root = BLOCKS.parse(text);
        for (Node child = root.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof FencedCodeBlock) {
                out.add(new int[] {SourceSpans.start(child), SourceSpans.end(child)});
            }
        }
        return out;
    }

    /**
     * Whether a fence's info string names a suggestion, which a forge shows as a fix.
     *
     * @param info The text after the opening marks, or {@code null}.
     * @return {@code true} when its first word is {@code suggestion}, in any case.
     */
    static boolean isSuggestion(@Nullable String info) {
        return info != null && info.strip().split("[ \t]", 2)[0].equalsIgnoreCase("suggestion");
    }

    /**
     * Returns the length of the longest run of backticks in a text.
     *
     * @param text Any text.
     * @return The run's length, 0 when there is no backtick.
     */
    static int longestBacktickRun(String text) {
        int longest = 0;
        int run = 0;
        for (int i = 0; i < text.length(); i++) {
            run = text.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        return longest;
    }

    /**
     * Builds the fence a forge shows as a suggested change, held to profile 2's bounds.
     *
     * @param inserted The replacement's text, whose lines end in a line feed as SARIF writes them.
     * @param anchored The number of lines the fix replaces.
     * @return The fence, its marks longer than every backtick run of the text.
     * @throws ReviewRefusal {@code UnsafeText} for a refused character, {@code ProfileViolation}
     *     for a fix over the bounds.
     */
    static String suggestion(String inserted, int anchored) {
        final String refused = RefusedCharacters.find(inserted);
        if (refused != null) {
            throw new ReviewRefusal(ReviewRefusal.Reason.UNSAFE_TEXT, refused, "fixes");
        }
        final String marks = "`".repeat(Math.max(3, longestBacktickRun(inserted) + 1));
        // SARIF's inserted lines end in a line feed; the fence holds the lines without the last.
        final String lines =
                inserted.endsWith("\n") ? inserted.substring(0, inserted.length() - 1) : inserted;
        bounded(lines, inserted, anchored);
        return marks
                + "suggestion\n"
                + (lines.isEmpty() && inserted.isEmpty() ? "" : lines + "\n")
                + marks;
    }

    /** Holds a suggestion to profile 2's bounds, which the forge would otherwise take or refuse. */
    private static void bounded(String lines, String inserted, int anchored) {
        if (inserted.getBytes(StandardCharsets.UTF_8).length > FIX_BYTES) {
            throw tooMuch("a fix over " + FIX_BYTES + " bytes");
        }
        final String[] each = lines.isEmpty() ? new String[0] : lines.split("\n", -1);
        if (each.length > anchored + FIX_EXTRA_LINES) {
            throw tooMuch("a fix of more lines than its anchor's and " + FIX_EXTRA_LINES + " more");
        }
        for (final String line : each) {
            if (line.codePointCount(0, line.length()) > FIX_LINE) {
                throw tooMuch("a fix line over " + FIX_LINE + " characters");
            }
        }
    }

    private static ReviewRefusal tooMuch(String detail) {
        return new ReviewRefusal(ReviewRefusal.Reason.PROFILE_VIOLATION, detail, "fixes");
    }
}
