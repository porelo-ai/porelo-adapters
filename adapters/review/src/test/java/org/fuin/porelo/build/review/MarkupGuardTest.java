package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.review.TestSupport.assertViolation;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarkupGuardTest {

    private static final String BIDI = "&#x202E;";

    private static List<int[]> refuseMarkup(String body) {
        final List<int[]> text = new ArrayList<>();
        MarkupGuard.refuseMarkup(ForgeMarkdown.parse(body), body, text);
        return text;
    }

    @Test
    void plainTextYieldsItsRange() {
        assertThat(refuseMarkup("hello")).as("one text range").hasSize(1);
    }

    @Test
    void textInACodeSpanYieldsNoRange() {
        assertThat(refuseMarkup("`@octo`")).as("code is no text").isEmpty();
    }

    @Test
    void textInAFencedBlockYieldsNoRange() {
        assertThat(refuseMarkup("```\n&amp; @octo\n```"))
                .as("a fence holds code, where a reference and a mention are harmless")
                .isEmpty();
    }

    @Test
    void textInAnIndentedBlockYieldsNoRange() {
        assertThat(refuseMarkup("    &amp; @octo")).as("indented code is no text").isEmpty();
    }

    @Test
    void inlineHtmlIsRefused() {
        assertViolation(() -> refuseMarkup("a <b>x</b>"), "HTML; code goes in a code span");
    }

    @Test
    void blockHtmlIsRefused() {
        assertViolation(() -> refuseMarkup("<div>x</div>"), "HTML; code goes in a code span");
    }

    @Test
    void aSuggestionFenceIsRefusedInAnyCase() {
        assertViolation(
                () -> refuseMarkup("```SuGgEsTiOn\nx\n```"),
                "a suggestion fence; a fix goes in fixes");
    }

    @Test
    void anOrdinaryFenceIsAllowed() {
        assertThat(refuseMarkup("```java\nint a;\n```")).as("no refusal").isEmpty();
    }

    @Test
    void anAutolinkIsRefused() {
        assertViolation(
                () -> refuseMarkup("<https://example.org>"),
                "an autolink; code goes in a code span");
    }

    @Test
    void aLinkWithALabelIsAllowed() {
        assertThat(refuseMarkup("[x](https://example.org)")).as("its label").hasSize(1);
    }

    @Test
    void anImageIsRefused() {
        assertViolation(
                () -> refuseMarkup("![x](https://example.org/a.png)"),
                "an image, which GitHub fetches from its address");
    }

    @Test
    void aCharacterReferenceInTextIsRefused() {
        assertViolation(
                () -> refuseMarkup("a &#64;octo b"),
                "a character reference; code goes in a code span");
    }

    @Test
    void aReferenceDecodingToARefusedCharacterInALinkDestinationIsRefused() {
        assertViolation(
                () -> refuseMarkup("[x](a" + BIDI + "b)"), "a character reference to U+202E at 1");
    }

    @Test
    void aReferenceDecodingToARefusedCharacterInALinkTitleIsRefused() {
        assertViolation(
                () -> refuseMarkup("[x](a \"t" + BIDI + "\")"),
                "a character reference to U+202E at 1");
    }

    @Test
    void aReferenceDecodingToARefusedCharacterInADefinitionDestinationIsRefused() {
        assertViolation(
                () -> refuseMarkup("[x]: a" + BIDI + "b"), "a character reference to U+202E at 1");
    }

    @Test
    void aReferenceDecodingToARefusedCharacterInADefinitionTitleIsRefused() {
        assertViolation(
                () -> refuseMarkup("[x]: a \"t" + BIDI + "\""),
                "a character reference to U+202E at 1");
    }

    @Test
    void aReferenceDecodingToARefusedCharacterInAFenceInfoIsRefused() {
        assertViolation(
                () -> refuseMarkup("```a" + BIDI + "\nx\n```"),
                "a character reference to U+202E at 1");
    }

    @Test
    void aLinkWithAnOrdinaryTitleAndDestinationIsAllowed() {
        assertThat(refuseMarkup("[x](a \"t\")")).as("nothing decoded to a refusal").hasSize(1);
    }
}
