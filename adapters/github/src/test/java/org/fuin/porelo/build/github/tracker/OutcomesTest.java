package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.issues.api.Failure;
import org.junit.jupiter.api.Test;

/** What the caller is told of a part GitHub refused for its rate. */
class OutcomesTest {

    @Test
    void aHoldThatEndedMeanwhileIsNotToldAsAMinute() {
        // Harm: a caller waits out a minute nobody asked for while writes may go.
        final Outcomes.Result result =
                Outcomes.of(Batch.Outcome.rateLimited("slow down"), null, null);

        assertThat(result.failure())
                .as("the wait told when nothing is held any more")
                .isEqualTo(new Failure.RateLimited(Duration.ofSeconds(1), "slow down"));
    }
}
