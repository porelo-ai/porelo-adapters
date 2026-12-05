package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.review.TestSupport.OVERRIDE;
import static org.fuin.porelo.build.review.TestSupport.assertRefused;

import org.fuin.porelo.build.api.review.ProfileCheck;
import org.junit.jupiter.api.Test;

class MarkdownFencesTest {

    private static final int BYTES = ProfileCheck.MAX_TEXT_BYTES;

    private static final int EXTRA_LINES = ProfileCheck.EXTRA_REPLACEMENT_LINES;

    private static final int LINE = ProfileCheck.MAX_REPLACEMENT_LINE;

    @Test
    void aTopLevelFenceIsFoundWithItsRange() {
        final String text = "a\n\n```\nx\n```\n";
        assertThat(MarkdownFences.fences(text))
                .as("start of the opening line, end after the closing one")
                .hasSize(1)
                .allSatisfy(
                        range ->
                                assertThat(text.substring(range[0], range[1]))
                                        .startsWith("```")
                                        .endsWith("```"));
    }

    @Test
    void aFenceInsideAQuoteIsNotFound() {
        assertThat(MarkdownFences.fences("> ```\n> x\n> ```\n")).as("nested").isEmpty();
    }

    @Test
    void anOpenFenceRunsToTheEnd() {
        assertThat(MarkdownFences.fences("```\nx")).as("unclosed still a block").hasSize(1);
    }

    @Test
    void suggestionIsRecognizedInAnyCaseAndWithText() {
        assertThat(MarkdownFences.isSuggestion("Suggestion")).as("case").isTrue();
        assertThat(MarkdownFences.isSuggestion("  suggestion extra")).as("after blanks").isTrue();
        assertThat(MarkdownFences.isSuggestion("suggestion\textra")).as("tab").isTrue();
        assertThat(MarkdownFences.isSuggestion("suggestions")).as("longer word").isFalse();
        assertThat(MarkdownFences.isSuggestion("java")).as("other language").isFalse();
        assertThat(MarkdownFences.isSuggestion("")).as("empty").isFalse();
        assertThat(MarkdownFences.isSuggestion(null)).as("none").isFalse();
    }

    @Test
    void theLongestBacktickRunIsCounted() {
        assertThat(MarkdownFences.longestBacktickRun("")).as("empty").isZero();
        assertThat(MarkdownFences.longestBacktickRun("abc")).as("none").isZero();
        assertThat(MarkdownFences.longestBacktickRun("`a``b```"))
                .as("last is longest")
                .isEqualTo(3);
        assertThat(MarkdownFences.longestBacktickRun("```a`")).as("first is longest").isEqualTo(3);
    }

    @Test
    void aSuggestionHoldsTheLinesWithoutTheLastLineFeed() {
        assertThat(MarkdownFences.suggestion("int a;\nint b;\n", 2))
                .as("three marks and the info word")
                .isEqualTo("```suggestion\nint a;\nint b;\n```");
    }

    @Test
    void aSuggestionWithNoTrailingLineFeedHoldsItsLines() {
        assertThat(MarkdownFences.suggestion("int a;", 1))
                .as("the text is taken as it is")
                .isEqualTo("```suggestion\nint a;\n```");
    }

    @Test
    void aDeletingSuggestionHoldsNoLine() {
        assertThat(MarkdownFences.suggestion("", 1))
                .as("an empty fix deletes the lines")
                .isEqualTo("```suggestion\n```");
    }

    @Test
    void aSuggestionOfABlankLineKeepsIt() {
        assertThat(MarkdownFences.suggestion("\n", 1))
                .as("one empty line, not none")
                .isEqualTo("```suggestion\n\n```");
    }

    @Test
    void theMarksOutgrowEveryBacktickRunOfTheFix() {
        assertThat(MarkdownFences.suggestion("a ``` b\n", 1))
                .as("four marks around a run of three")
                .isEqualTo("````suggestion\na ``` b\n````");
        assertThat(MarkdownFences.suggestion("a `` b\n", 1))
                .as("three marks are the least, even around a run of two")
                .startsWith("```suggestion");
    }

    @Test
    void aRefusedCharacterInAFixIsUnsafeText() {
        assertRefused(
                () -> MarkdownFences.suggestion("a" + OVERRIDE + "b\n", 1),
                ReviewRefusal.Reason.UNSAFE_TEXT,
                "fixes",
                "U+202E at 1");
    }

    @Test
    void aFixOfExactlyTheByteLimitIsAccepted() {
        final String fix = "x".repeat(399) + "\n";
        final String exact = fix.repeat(20) + "y".repeat(BYTES - 20 * fix.length() - 1) + "\n";
        assertThat(exact.length()).as("the fix's size").isEqualTo(BYTES);
        assertThat(MarkdownFences.suggestion(exact, 21)).as("accepted").startsWith("```suggestion");
    }

    @Test
    void aFixOneByteOverTheLimitIsRefused() {
        final String fix = "x".repeat(399) + "\n";
        final String over = fix.repeat(20) + "y".repeat(BYTES - 20 * fix.length()) + "\n";
        assertRefused(
                () -> MarkdownFences.suggestion(over, 21),
                ReviewRefusal.Reason.PROFILE_VIOLATION,
                "fixes",
                "a fix over " + BYTES + " bytes");
    }

    @Test
    void theByteLimitCountsBytesNotCharacters() {
        // Two bytes each: 4221 characters in all, but 8442 bytes.
        final String fix = ("é".repeat(200) + "\n").repeat(21);
        assertRefused(
                () -> MarkdownFences.suggestion(fix, 21),
                ReviewRefusal.Reason.PROFILE_VIOLATION,
                "fixes",
                "a fix over " + BYTES + " bytes");
    }

    @Test
    void aFixWithTooManyLinesIsRefused() {
        assertRefused(
                () -> MarkdownFences.suggestion("x\n".repeat(EXTRA_LINES + 2), 1),
                ReviewRefusal.Reason.PROFILE_VIOLATION,
                "fixes",
                "a fix of more lines than its anchor's and " + EXTRA_LINES + " more");
    }

    @Test
    void aFixOfTheAnchorsLinesAndTheExtraOnesIsAccepted() {
        assertThat(MarkdownFences.suggestion("x\n".repeat(EXTRA_LINES + 1), 1))
                .as("the limit itself")
                .startsWith("```suggestion");
    }

    @Test
    void aFixLineOverTheLengthLimitIsRefused() {
        assertRefused(
                () -> MarkdownFences.suggestion("x".repeat(LINE + 1) + "\n", 1),
                ReviewRefusal.Reason.PROFILE_VIOLATION,
                "fixes",
                "a fix line over " + LINE + " characters");
    }

    @Test
    void aFixLineOfExactlyTheLengthLimitIsAccepted() {
        assertThat(MarkdownFences.suggestion("x".repeat(LINE) + "\n", 1))
                .as("the limit itself")
                .startsWith("```suggestion");
    }

    @Test
    void aFixLineIsCountedInCodePoints() {
        final String pair = TestSupport.character(0x1F600);
        assertThat(MarkdownFences.suggestion(pair.repeat(LINE) + "\n", 1))
                .as("400 emoji are 800 chars but 400 code points")
                .startsWith("```suggestion");
        assertRefused(
                () -> MarkdownFences.suggestion(pair.repeat(LINE + 1) + "\n", 1),
                ReviewRefusal.Reason.PROFILE_VIOLATION,
                "fixes",
                "a fix line over " + LINE + " characters");
    }
}
