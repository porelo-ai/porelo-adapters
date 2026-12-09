package org.fuin.porelo.issues.api.view;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;

/**
 * The open issues of a board's scopes that are no items of the board: all of them, or what changed
 * since a token. One token holds every scope's mark; a scope that failed fails only itself and
 * keeps its old mark in the token, so the next question asks it again.
 *
 * @param token the scopes' lists as they stand now, for the next question
 * @param changed the issues that changed or came into the lists, as they stand now; every issue
 *     when {@code whole}
 * @param gone the issues that left the lists: closed, moved onto the board, or out of the scope
 * @param whole true when no token was given or the one given was of no use any more: then {@code
 *     changed} is every such issue of the scopes that did not fail, and the caller drops what it
 *     held of them
 * @param failed the scopes whose list could not be read, each with why; what the caller held of
 *     them stands
 */
public record UnlistedContent(
        ChangeToken token,
        List<Issue> changed,
        List<IssueRef> gone,
        boolean whole,
        Map<ScopeRef, Failure> failed) {

    /** Copies the collections. */
    public UnlistedContent {
        changed = List.copyOf(changed);
        gone = List.copyOf(gone);
        failed = Map.copyOf(failed);
    }

    /**
     * Answers whether nothing changed and no scope failed.
     *
     * @return whether the lists stand as they did
     */
    public boolean none() {
        return !whole && changed.isEmpty() && gone.isEmpty() && failed.isEmpty();
    }
}
