package org.fuin.porelo.issues.api.model;

/**
 * What a tracker may lack. A board's {@link Schema} names what it offers, so a caller knows before
 * it asks; a command or view asked of a tracker that lacks it is answered not supported, with
 * nothing sent.
 */
public enum Capability {
    /** Issue types: {@code SetType}, and a type on {@code CreateIssue}. */
    ISSUE_TYPES,
    /** More than one assignee on an issue. */
    SEVERAL_ASSIGNEES,
    /** A reason on a close, completed or not planned. */
    CLOSE_REASONS,
    /** An issue as a part of another: {@code SetParent}, {@code SetChildren}. */
    PARENTS,
    /** An order among an issue's parts: the order of {@code SetChildren} is kept. */
    CHILD_ORDER,
    /** Issues that wait on others: {@code SetBlockers}. */
    BLOCKERS,
    /** An order on the board: {@code Rank}. */
    RANK,
    /** Open issues that are not on the board: the view {@code Unlisted}, and {@code PutOnBoard}. */
    UNLISTED,
    /** A list of labels per scope: the view {@code Labels}. */
    LABEL_LIST,
    /** Changing that list: {@code CreateLabel}, {@code UpdateLabel}, {@code DeleteLabel}. */
    LABEL_EDIT
}
