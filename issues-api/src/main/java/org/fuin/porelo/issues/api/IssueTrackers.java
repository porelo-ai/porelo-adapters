package org.fuin.porelo.issues.api;

import org.fuin.porelo.issues.api.model.BoardRef;

/** One kind of tracker, such as GitHub or Jira Data Center: opens its boards. */
public interface IssueTrackers {

    /**
     * Opens one board for one caller. Nothing is sent yet.
     *
     * @param access where the tracker is and the token lent for the calls
     * @param board the board every command and view of the tracker answered means
     * @return the board's tracker
     */
    IssueTracker open(Access access, BoardRef board);
}
