package org.fuin.porelo.issues.api.view;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.junit.jupiter.api.Test;

class ChangesTest {

    @Test
    void aPollWithARefusedScopeIsNotNothingChanged() {
        // Harm: a caller that skips an answer with nothing changed never learns that a scope's
        // list was refused, and shows it as current.
        final Changes changes =
                new Changes(
                        new ChangeToken("t"),
                        List.of(),
                        List.of(),
                        false,
                        Map.of(new ScopeRef("acme/lib"), new Failure.NotFound("acme/lib", "Gone")));

        assertThat(changes.none()).as("a refused scope is something to tell").isFalse();
    }

    @Test
    void aPollWithNothingChangedAndNoScopeRefusedIsNone() {
        // Harm: a quiet poll is taken for a change, and the caller redraws for nothing.
        final Changes changes =
                new Changes(new ChangeToken("t"), List.of(), List.of(), false, Map.of());

        assertThat(changes.none()).as("nothing changed").isTrue();
    }
}
