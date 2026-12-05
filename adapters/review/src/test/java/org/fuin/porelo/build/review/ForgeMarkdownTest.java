package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.review.TestSupport.OVERRIDE;
import static org.fuin.porelo.build.review.TestSupport.assertRefused;
import static org.fuin.porelo.build.review.TestSupport.assertViolation;
import static org.fuin.porelo.build.review.TestSupport.character;

import org.junit.jupiter.api.Test;

class ForgeMarkdownTest {

    @Test
    void aForgejoLoginStartingWithAnUnderscoreBecomesACodeSpan() {
        assertThat(ForgeMarkdown.toForge("ask @_bot now"))
                .as("Forgejo notifies @_bot, which GitHub's login form would miss")
                .isEqualTo("ask `@_bot` now");
    }

    @Test
    void aForgejoLoginHoldingADotAndAnUnderscoreBecomesOneCodeSpan() {
        assertThat(ForgeMarkdown.toForge("see @a_b.c here"))
                .as("the whole login is spanned, so no shorter mention is left")
                .isEqualTo("see `@a_b.c` here");
    }

    @Test
    void aGitHubLoginStillBecomesACodeSpan() {
        assertThat(ForgeMarkdown.toForge("thanks @octo-cat"))
                .as("the wider form keeps GitHub's logins")
                .isEqualTo("thanks `@octo-cat`");
    }

    @Test
    void aSentencesFullStopAfterALoginStaysOutsideTheCodeSpan() {
        assertThat(ForgeMarkdown.toForge("ask @a_b."))
                .as("a login never ends in a dot, so the full stop is the sentence's")
                .isEqualTo("ask `@a_b`.");
    }

    @Test
    void aMentionSplitByEmphasisIsRefused() {
        assertViolation(
                () -> ForgeMarkdown.toForge("Ask @_bot_."),
                "a mention that a code span cannot hold");
    }

    @Test
    void aMentionInsideEmphasisAfterAnotherIsRefused() {
        assertViolation(
                () -> ForgeMarkdown.toForge("Ask @_bot and @user_."),
                "a mention that a code span cannot hold");
    }

    @Test
    void aMentionWithinStrongEmphasisStillBecomesACodeSpan() {
        assertThat(ForgeMarkdown.toForge("see **@octocat** here"))
                .as("emphasis around a whole mention keeps it escapable")
                .isEqualTo("see **`@octocat`** here");
    }

    @Test
    void aSentencesFullStopAfterATeamStaysOutsideTheCodeSpan() {
        assertThat(ForgeMarkdown.toForge("ask @org/team."))
                .as("a team name never ends in a dot, so the full stop is the sentence's")
                .isEqualTo("ask `@org/team`.");
    }

    @Test
    void anAddressIsNoMention() {
        assertThat(ForgeMarkdown.toForge("mail me at someone@example.org"))
                .as("an at sign after a letter mentions no one on either forge")
                .isEqualTo("mail me at someone@example.org");
    }

    @Test
    void doubledBracesBecomeSingleOnes() {
        assertThat(ForgeMarkdown.toForge("use {{x}} here"))
                .as("the profile writes a literal brace doubled")
                .isEqualTo("use {x} here");
    }

    @Test
    void aSingleBraceIsRefusedWithItsPosition() {
        assertViolation(
                () -> ForgeMarkdown.toForge("a { b"),
                "a single brace at 2; a literal brace is written doubled");
    }

    @Test
    void aTrailingSingleBraceIsRefused() {
        assertViolation(
                () -> ForgeMarkdown.toForge("end }"),
                "a single brace at 4; a literal brace is written doubled");
    }

    @Test
    void aRefusedCharacterIsUnsafeText() {
        assertRefused(
                () -> ForgeMarkdown.toForge("a" + OVERRIDE + "b"),
                ReviewRefusal.Reason.UNSAFE_TEXT,
                "message.text",
                "U+202E at 1");
    }

    @Test
    void aBodyOfExactlyTheLimitIsAccepted() {
        assertThat(ForgeMarkdown.toForge("a".repeat(ReviewText.BODY_LIMIT)))
                .as("the limit itself")
                .hasSize(ReviewText.BODY_LIMIT);
    }

    @Test
    void aBodyOneCharacterOverTheLimitIsTooLarge() {
        assertRefused(
                () -> ForgeMarkdown.toForge("a".repeat(ReviewText.BODY_LIMIT + 1)),
                ReviewRefusal.Reason.TOO_LARGE,
                "message.text",
                "over " + ReviewText.BODY_LIMIT + " characters");
    }

    @Test
    void theLimitCountsSurrogatePairsAsOneCharacter() {
        final String pair = character(0x1F600);
        assertThat(ForgeMarkdown.toForge(pair.repeat(ReviewText.BODY_LIMIT)))
                .as("65536 code points are 131072 chars")
                .hasSize(2 * ReviewText.BODY_LIMIT);
        assertRefused(
                () -> ForgeMarkdown.toForge(pair.repeat(ReviewText.BODY_LIMIT + 1)),
                ReviewRefusal.Reason.TOO_LARGE,
                "message.text",
                "over " + ReviewText.BODY_LIMIT + " characters");
    }

    @Test
    void mentionsMadeCodeSpansThatPassTheLimitAreTooLarge() {
        final String message = "@a ".repeat(ReviewText.BODY_LIMIT / 3);
        assertRefused(
                () -> ForgeMarkdown.toForge(message),
                ReviewRefusal.Reason.TOO_LARGE,
                "message.text",
                "over " + ReviewText.BODY_LIMIT + " characters once its mentions are code spans");
    }

    @Test
    void aMentionNextToABacktickGetsMarksLongerThanTheBody() {
        assertThat(ForgeMarkdown.toForge("a `x` @octo"))
                .as("the marks are two backticks, longer than the body's one")
                .isEqualTo("a `x` ``@octo``");
    }

    @Test
    void anEscapedBackslashIsOneBackslash() {
        assertThat(ForgeMarkdown.fromProfile("a \\\\ b"))
                .as("the profile writes a backslash doubled")
                .isEqualTo("a \\ b");
    }

    @Test
    void aBackslashBeforeAnotherCharacterIsRefused() {
        assertViolation(
                () -> ForgeMarkdown.fromProfile("a \\n b"),
                "a backslash at 2 escapes no backslash or bracket");
    }

    @Test
    void aBackslashAtTheEndIsRefused() {
        assertViolation(
                () -> ForgeMarkdown.fromProfile("ab\\"),
                "a backslash at 2 escapes no backslash or bracket");
    }
}
