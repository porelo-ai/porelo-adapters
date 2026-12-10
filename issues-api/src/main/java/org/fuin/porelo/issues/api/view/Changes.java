package org.fuin.porelo.issues.api.view;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;

/**
 * What changed on a board since a token, whoever changed it and whatever changed - a value, a link,
 * a place. It covers what {@link BoardContent} covers: the board's items, the open issues of the
 * board's scopes that are no items, and the issues off the board that an item waits on; {@link
 * Issue#onBoard()} tells them apart, and an issue that moves between them is answered as changed.
 *
 * <p>The implementation answers it after a soft refresh of its cache, from that cache: every issue
 * whose cache time is after the token's time, and every issue that left after it. A cache time is
 * never at or before one the implementation has already given in a token, so a caller that follows
 * the tokens from answer to answer is told of every change the cache took. An implementation that
 * cannot keep this throws, and never answers less in silence.
 *
 * @param token the cache time of this answer, for the next question, kept by the caller beside the
 *     board it holds
 * @param changed the issues whose cache time is after the token given, as the cache holds them
 * @param gone the issues that left what the board covers after the token given: off the board and
 *     not an open issue of its scopes nor a blocker of an item
 * @param whole true when the token given is from before the implementation's last hard refresh or
 *     is one it never gave: then {@code changed} is the whole board, answered from the cache, and
 *     the caller replaces what it held
 * @param failed the scopes whose read the tracker refused, each with why; what the caller held of
 *     them stands, and the next soft refresh reads them again. A failure of the quick check itself
 *     is no entry here: the read fails, and the caller keeps its token
 */
public record Changes(
        ChangeToken token,
        List<Issue> changed,
        List<IssueRef> gone,
        boolean whole,
        Map<ScopeRef, Failure> failed) {

    /** Copies the collections. */
    public Changes {
        changed = List.copyOf(changed);
        gone = List.copyOf(gone);
        failed = Map.copyOf(failed);
    }

    /**
     * Answers whether nothing changed and no scope failed.
     *
     * @return whether the board stands as it did
     */
    public boolean none() {
        return !whole && changed.isEmpty() && gone.isEmpty() && failed.isEmpty();
    }
}
