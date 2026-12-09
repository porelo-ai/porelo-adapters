package org.fuin.porelo.issues.api.view;

import java.util.List;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;

/**
 * A whole board: its items, the open issues of its scopes that are no items, and the issues off the
 * board that an item waits on. {@link Issue#onBoard()} tells an item from the others.
 *
 * @param issues the board's items in the board's order, then the issues off the board
 * @param token the board as it was read, for asking what changed since
 */
public record BoardContent(List<Issue> issues, ChangeToken token) {

    /** Copies the list. */
    public BoardContent {
        issues = List.copyOf(issues);
    }
}
