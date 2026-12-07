package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

/** An issues refusal always carries what its reason declares. */
class ForgeIssuesRefusedTest {

    @Test
    void aConflictOrRefusalIsMadeOnlyWithWhatItCarries() {
        for (final ForgeIssuesRefused.Reason reason :
                new ForgeIssuesRefused.Reason[] {
                    ForgeIssuesRefused.Reason.CONFLICT, ForgeIssuesRefused.Reason.REFUSED
                }) {
            assertThatThrownBy(() -> new ForgeIssuesRefused(reason))
                    .as(reason.name())
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE).reason())
                .isEqualTo(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
    }

    @Test
    void aRefusalsReferenceIsAReferenceOrAbsent() {
        for (final String reference : new String[] {"", " ", "bad ref"}) {
            assertThatThrownBy(() -> ForgeIssuesRefused.refused("board", reference))
                    .as("'%s'", reference)
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(ForgeIssuesRefused.refused("board", null).reference()).isNull();
        assertThat(ForgeIssuesRefused.refused("board", "T-7").reference()).isEqualTo("T-7");
    }
}
