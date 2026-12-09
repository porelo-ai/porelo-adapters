package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class RateLimitDetailTest {

    private static final String TOKEN = "lent-token-of-the-test";

    @Test
    void aTrackersWordsCarryNoTokenAndNoMoreThanTheirBound() {
        // Harm: the lent token shown to a person inside the tracker's words, or a reply swollen by
        // them.
        assertThat(IssuesProtocol.detail("refused for " + TOKEN + " now", TOKEN))
                .as("the token taken out")
                .isEqualTo("refused for [token] now");
        assertThat(IssuesProtocol.detail("x".repeat(2000), TOKEN))
                .as("cut to the bound")
                .hasSize(IssuesProtocol.MAX_DETAIL_CHARACTERS);
        assertThat(IssuesProtocol.detail("line\u0000break", TOKEN)).as("no plain text").isNull();
        assertThat(IssuesProtocol.detail("  ", TOKEN)).as("nothing said").isNull();
    }
}
