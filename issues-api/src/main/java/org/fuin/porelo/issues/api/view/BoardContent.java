package org.fuin.porelo.issues.api.view;

import java.util.List;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;

/**
 * A whole board.
 *
 * @param issues every item of the board, in the board's order
 * @param token the board as it was read, for asking what changed since
 */
public record BoardContent(List<Issue> issues, ChangeToken token) {

    /** Copies the list. */
    public BoardContent {
        issues = List.copyOf(issues);
    }
}
