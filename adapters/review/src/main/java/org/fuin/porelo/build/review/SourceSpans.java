package org.fuin.porelo.build.review;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.commonmark.node.Node;
import org.commonmark.node.SourceSpan;

/**
 * Places parsed nodes in the text they came from and edits that text by ranges. A node the parser
 * cannot place is refused, never guessed.
 */
final class SourceSpans {

    private SourceSpans() {}

    /** One replacement of a range of the text; an insertion when the range is empty. */
    record Edit(int start, int end, String with) {}

    /**
     * Returns a node's source spans.
     *
     * @param node A node of a parse that included source spans.
     * @return Its spans, never empty.
     * @throws IllegalStateException When the parser placed the node nowhere.
     */
    static List<SourceSpan> spans(Node node) {
        final List<SourceSpan> spans = node.getSourceSpans();
        if (spans.isEmpty()) {
            throw new IllegalStateException(
                    "The parser placed no " + node.getClass().getSimpleName() + " in the text");
        }
        return spans;
    }

    /** Returns the index of a node's first character. */
    static int start(Node node) {
        return spans(node).get(0).getInputIndex();
    }

    /** Returns the index after a node's last character. */
    static int end(Node node) {
        final List<SourceSpan> spans = spans(node);
        return end(spans.get(spans.size() - 1));
    }

    /** Returns the index after a span's last character. */
    static int end(SourceSpan span) {
        return span.getInputIndex() + span.getLength();
    }

    /**
     * Applies edits to a text.
     *
     * @param text The text.
     * @param edits Replacements of ranges that do not overlap, in any order.
     * @return The edited text.
     * @throws IllegalStateException When two edits cover one range.
     */
    static String apply(String text, List<Edit> edits) {
        final List<Edit> sorted =
                edits.stream()
                        .sorted(Comparator.comparingInt(Edit::start).thenComparingInt(Edit::end))
                        .toList();
        final StringBuilder out = new StringBuilder(text.length());
        int at = 0;
        for (final Edit edit : sorted) {
            if (edit.start() < at) {
                throw new IllegalStateException("Two edits of one range of the text");
            }
            out.append(text, at, edit.start()).append(edit.with());
            at = edit.end();
        }
        return out.append(text, at, text.length()).toString();
    }

    /**
     * Joins ranges that touch, so a mention split over two text nodes is found whole.
     *
     * @param ranges Start and end pairs, in any order.
     * @return The joined ranges in order, as new arrays.
     */
    static List<int[]> merged(List<int[]> ranges) {
        final List<int[]> sorted =
                ranges.stream().sorted(Comparator.comparingInt((int[] r) -> r[0])).toList();
        final List<int[]> out = new ArrayList<>();
        for (final int[] range : sorted) {
            final int[] last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last != null && range[0] <= last[1]) {
                last[1] = Math.max(last[1], range[1]);
            } else {
                out.add(new int[] {range[0], range[1]});
            }
        }
        return out;
    }
}
