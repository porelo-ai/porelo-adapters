package org.fuin.porelo.issues.api.view;

import java.util.List;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;

/**
 * What changed on a board since a token, whoever changed it and whatever changed - a value, a link,
 * a place. How an implementation finds that out, and how much it reads for it, is its own matter, a
 * walk of the whole board included: this view is no part of a change's path.
 *
 * <p>No change is ever dropped. A kind of change the tracker shows only to a long read may be
 * answered some questions later than it was made, when the implementation next makes that read; a
 * caller that follows the tokens from answer to answer is told of every change. An implementation
 * that cannot keep this throws, and never answers less in silence.
 *
 * @param token the board as it stands now, for the next question
 * @param changed the issues that changed or came onto the board, as they stand now: as a read by
 *     name would answer them, never as a list that lags behind shows them
 * @param gone the issues that left the board
 * @param whole true when the token given was of no use any more, or the implementation found a
 *     change it could not name the issues of: then {@code changed} is the whole board, and the
 *     caller drops what it held
 */
public record Changes(ChangeToken token, List<Issue> changed, List<IssueRef> gone, boolean whole) {

    /** Copies the lists. */
    public Changes {
        changed = List.copyOf(changed);
        gone = List.copyOf(gone);
    }

    /**
     * Answers whether nothing changed.
     *
     * @return whether the board stands as it did
     */
    public boolean none() {
        return !whole && changed.isEmpty() && gone.isEmpty();
    }
}
