package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;
import org.junit.jupiter.api.Test;

class SourceSpansTest {

    @Test
    void editsAreAppliedInTextOrderWhateverTheirOrder() {
        final String out =
                SourceSpans.apply(
                        "abcdef",
                        List.of(
                                new SourceSpans.Edit(4, 4, "Y"),
                                new SourceSpans.Edit(1, 1, "X"),
                                new SourceSpans.Edit(2, 3, "Z")));
        assertThat(out).as("insertions and a replacement").isEqualTo("aXbZdYef");
    }

    @Test
    void noEditsLeaveTheTextAsItIs() {
        assertThat(SourceSpans.apply("abc", List.of())).as("unchanged").isEqualTo("abc");
    }

    @Test
    void twoInsertionsAtOnePlaceKeepTheirOrderOfAddition() {
        assertThat(
                        SourceSpans.apply(
                                "ab",
                                List.of(
                                        new SourceSpans.Edit(1, 1, "1"),
                                        new SourceSpans.Edit(1, 1, "2"))))
                .as("a stable sort")
                .isEqualTo("a12b");
    }

    @Test
    void overlappingEditsAreRefused() {
        assertThatThrownBy(
                        () ->
                                SourceSpans.apply(
                                        "abcdef",
                                        List.of(
                                                new SourceSpans.Edit(1, 4, "x"),
                                                new SourceSpans.Edit(2, 3, "y"))))
                .as("one range covered twice")
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rangesThatTouchAreJoinedAndOthersKept() {
        final List<int[]> out =
                SourceSpans.merged(
                        List.of(
                                new int[] {10, 12},
                                new int[] {0, 3},
                                new int[] {3, 5},
                                new int[] {4, 4}));
        assertThat(out).as("two ranges").hasSize(2);
        assertThat(out.get(0)).as("joined").containsExactly(0, 5);
        assertThat(out.get(1)).as("apart").containsExactly(10, 12);
    }

    @Test
    void mergingDoesNotChangeItsInput() {
        final int[] range = {0, 2};
        SourceSpans.merged(List.of(range, new int[] {2, 9}));
        assertThat(range).as("the input range").containsExactly(0, 2);
    }

    @Test
    void aNodeIsPlacedInItsText() {
        final Node paragraph =
                Parser.builder()
                        .includeSourceSpans(IncludeSourceSpans.BLOCKS)
                        .build()
                        .parse("x\n\nhello\nworld")
                        .getLastChild();
        assertThat(paragraph).as("a paragraph").isInstanceOf(Paragraph.class);
        assertThat(SourceSpans.start(paragraph)).as("start").isEqualTo(3);
        assertThat(SourceSpans.end(paragraph)).as("end of its last line").isEqualTo(14);
    }

    @Test
    void aNodeTheParserDidNotPlaceIsRefused() {
        final Node unplaced = Parser.builder().build().parse("hello").getFirstChild();
        assertThatThrownBy(() -> SourceSpans.start(unplaced))
                .as("no source spans were asked for")
                .isInstanceOf(IllegalStateException.class);
    }
}
