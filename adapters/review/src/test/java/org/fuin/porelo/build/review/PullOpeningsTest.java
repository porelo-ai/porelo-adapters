package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.OffsetDateTime;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.junit.jupiter.api.Test;

class PullOpeningsTest {

    @Test
    void whatTheForgeSaidIsKeptAndTheTimeIsWrittenInUtcToTheSecond() {
        assertThat(
                        PullOpenings.of(
                                "opener",
                                7L,
                                "feature/x",
                                "forker",
                                "main",
                                OffsetDateTime.parse("2026-12-05T19:50:00.987+01:00")))
                .isEqualTo(
                        new PullRequestOpening(
                                "opener",
                                "7",
                                "feature/x",
                                "forker",
                                "main",
                                Instant.parse("2026-12-05T18:50:00Z")));
    }

    @Test
    void whatTheForgeLeftOutIsAbsent() {
        assertThat(PullOpenings.of(null, null, null, null, null, null))
                .isEqualTo(PullRequestOpening.UNKNOWN);
    }

    @Test
    void anEmptyValueAnIdBelowOneAndARefusedCharacterAreAbsent() {
        assertThat(PullOpenings.of("", 0L, "a‮b", "x".repeat(300), "", null))
                .isEqualTo(PullRequestOpening.UNKNOWN);
    }

    @Test
    void aBranchNameGitWouldNotAcceptIsAbsentInsteadOfFailingTheAnswer() {
        assertThat(PullOpenings.of(null, null, "a..b", null, "bad branch", null))
                .isEqualTo(PullRequestOpening.UNKNOWN);
    }

    @Test
    void aMomentIsWrittenInUtcToTheSecond() {
        assertThat(PullOpenings.instant(OffsetDateTime.parse("2026-12-05T18:50:00.5Z")))
                .isEqualTo(Instant.parse("2026-12-05T18:50:00Z"));
        assertThat(PullOpenings.instant(null)).isNull();
    }

    @Test
    void anAuthorWhoseIdIsBelowOneIsLeftOutWithItsId() {
        assertThat(PullOpenings.of("Ghost", -1L, "feature/x", null, "main", null))
                .isEqualTo(new PullRequestOpening(null, null, "feature/x", null, "main", null));
    }
}
