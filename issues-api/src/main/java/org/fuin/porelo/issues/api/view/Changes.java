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
 * How an implementation finds that out, and how much it reads for it, is its own matter, a walk of
 * the whole board included: this view is no part of a change's path.
 *
 * <p>No change is ever dropped. A kind of change the tracker shows only to a long read may be
 * answered some questions later than it was made, when the implementation next makes that read; a
 * caller that follows the tokens from answer to answer is told of every change. An implementation
 * that cannot keep this throws, and never answers less in silence.
 *
 * @param token the board as it stands now, for the next question, kept by the caller beside the
 *     board it holds and in memory only
 * @param changed the issues that changed or came into what the board covers, as they stand now: as
 *     a read by name would answer them, never as a list that lags behind shows them
 * @param gone the issues that left what the board covers: off the board and no longer an open issue
 *     of its scopes nor a blocker of an item
 * @param whole true when the token given could not be placed in the implementation's copy, or the
 *     implementation found a change it could not name the issues of: then {@code changed} is the
 *     whole board, answered from that copy, and the caller replaces what it held
 * @param failed the scopes whose list the tracker refused, each with why; what the caller held of
 *     them stands, and the token asks them again next time. A failure of the look itself is no
 *     entry here: the read fails, and the caller keeps its token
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
