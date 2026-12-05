package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PullBodyTest {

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
    void aBodyOverTheLimitIsRefused() {
        assertThatThrownBy(() -> PullBody.of("x".repeat(ReviewText.BODY_LIMIT + 1)))
                .isInstanceOfSatisfying(
                        ReviewRefusal.class,
                        e -> assertThat(e.reason()).isEqualTo(ReviewRefusal.Reason.TOO_LARGE));
    }
}
