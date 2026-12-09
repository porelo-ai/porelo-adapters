package org.fuin.porelo.issues.api.command;

import org.fuin.porelo.issues.api.model.IssueId;

/** A place in a board's order. */
public sealed interface Position {

    /** Before every other issue. */
    record First() implements Position {}

    /** After every other issue. */
    record Last() implements Position {}

    /**
     * Right before another issue.
     *
     * @param issue the other issue
     */
    record Before(IssueId issue) implements Position {}

    /**
     * Right after another issue.
     *
     * @param issue the other issue
     */
    record After(IssueId issue) implements Position {}
}
