package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MentionEscaperTest {

    private static String escaped(String body) {
        final List<SourceSpans.Edit> edits = new ArrayList<>();
        MentionEscaper.escapeMentions(body, 0, body.length(), "`", edits);
        return SourceSpans.apply(body, edits);
    }

    private static boolean left(String markdown) {
        return MentionEscaper.leftMention(ForgeMarkdown.parse(markdown));
    }

    @Test
    void aMentionAtTheStartOfTheTextIsWrapped() {
        assertThat(escaped("@octo hi"))
                .as("start of text counts as a word start")
                .isEqualTo("`@octo` hi");
    }

    @Test
    void aMentionAfterALetterIsNoMention() {
        assertThat(escaped("a@octo")).as("an address").isEqualTo("a@octo");
    }

    @Test
    void aMentionAfterAnAtSignIsNoMention() {
        assertThat(escaped("@@octo")).as("a second at sign").isEqualTo("@@octo");
    }

    @Test
    void aMentionAfterABackslashGetsASpaceBeforeItsMarks() {
        assertThat(escaped("\\@octo"))
                .as("the backslash must not escape the opening backtick")
                .isEqualTo("\\ `@octo`");
    }

    @Test
    void aMentionNextToBackticksIsSeparatedFromThem() {
        assertThat(escaped("`@octo`"))
                .as("no backtick pairs with the span's marks")
                .isEqualTo("` `@octo` `");
    }

    @Test
    void aTeamMentionIsWrappedWhole() {
        assertThat(escaped("@org/team x")).as("slug included").isEqualTo("`@org/team` x");
    }

    @Test
    void aRangeLeavesTheRestAlone() {
        final String body = "@a @b";
        final List<SourceSpans.Edit> edits = new ArrayList<>();
        MentionEscaper.escapeMentions(body, 0, 2, "`", edits);
        assertThat(SourceSpans.apply(body, edits)).as("only the first range").isEqualTo("`@a` @b");
    }

    @Test
    void aMentionInTextIsLeft() {
        assertThat(left("hi @octo")).as("text").isTrue();
    }

    @Test
    void aMentionInACodeSpanOrBlockIsNotLeft() {
        assertThat(left("hi `@octo`")).as("span").isFalse();
        assertThat(left("```\n@octo\n```")).as("fence").isFalse();
        assertThat(left("    @octo")).as("indented block").isFalse();
    }

    @Test
    void aMentionSplitByEmphasisIsLeft() {
        assertThat(left("@_bot_")).as("the forge strips the emphasis").isTrue();
        assertThat(left("@**octo**")).as("strong emphasis too").isTrue();
    }

    @Test
    void aCodeSpanBreaksAMentionInEmphasis() {
        assertThat(left("*@`x`*")).as("a span is a break").isFalse();
    }

    @Test
    void aMentionInANestedBlockIsLeft() {
        assertThat(left("> * @octo")).as("quote and list").isTrue();
    }
}
