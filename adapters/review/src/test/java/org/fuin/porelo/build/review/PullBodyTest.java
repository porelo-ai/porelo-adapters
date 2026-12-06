package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PullBodyTest {

    /** One scalar value that Java holds in two chars. */
    private static final String EMOJI = Character.toString(0x1F600);

    @Test
    void aMentionBecomesACodeSpanSoItNotifiesNoOne() {
        assertThat(PullBody.of("Thanks @someone and @org/team"))
                .isEqualTo("Thanks `@someone` and `@org/team`");
    }

    @Test
    void literalBracesAndBackslashesAreKeptAsWritten() {
        assertThat(PullBody.of("a {b} c\\d")).isEqualTo("a {b} c\\d");
    }

    @Test
    void lineBreaksOfWindowsAreOneLineFeed() {
        assertThat(PullBody.of("a\r\nb")).isEqualTo("a\nb");
    }

    @ParameterizedTest
    @ValueSource(strings = {"a‮b", "<b>x</b>", "<https://example.org/>", "&amp;"})
    void aRefusedTextIsRefused(final String text) {
        assertThatThrownBy(() -> PullBody.of(text)).isInstanceOf(ReviewRefusal.class);
    }

    @Test
    void aBodyOfExactlyTheLimitInScalarValuesIsTaken() {
        final String body = EMOJI.repeat(ReviewText.BODY_LIMIT);

        assertThat(PullBody.of(body))
                .as("Review2 counts Unicode scalar values, so the limit holds twice as many chars")
                .hasSize(2 * ReviewText.BODY_LIMIT);
    }

    @Test
    void aBodyOneScalarValueOverTheLimitIsRefused() {
        assertThatThrownBy(() -> PullBody.of(EMOJI.repeat(ReviewText.BODY_LIMIT + 1)))
                .as("one scalar value over the limit is refused, however many chars it takes")
                .isInstanceOfSatisfying(
                        ReviewRefusal.class,
                        e -> assertThat(e.reason()).isEqualTo(ReviewRefusal.Reason.TOO_LARGE));
    }

    @Test
    void aCloseCommentOfExactlyTheLimitIsPostedWhole() {
        assertThat(CloseComment.body("x".repeat(ReviewText.BODY_LIMIT)))
                .as("a comment of exactly the limit is posted whole")
                .hasSize(ReviewText.BODY_LIMIT);
    }

    @Test
    void aCloseCommentOverTheLimitIsRefused() {
        assertThatThrownBy(() -> CloseComment.body("x".repeat(ReviewText.BODY_LIMIT + 1)))
                .as("one character over is refused before anything is written")
                .isInstanceOfSatisfying(
                        ReviewRefusal.class,
                        e -> assertThat(e.reason()).isEqualTo(ReviewRefusal.Reason.TOO_LARGE));
    }

    @Test
    void aBodyOverTheLimitIsRefused() {
        assertThatThrownBy(() -> PullBody.of("x".repeat(ReviewText.BODY_LIMIT + 1)))
                .isInstanceOfSatisfying(
                        ReviewRefusal.class,
                        e -> assertThat(e.reason()).isEqualTo(ReviewRefusal.Reason.TOO_LARGE));
    }
}
