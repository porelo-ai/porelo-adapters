package org.fuin.porelo.issues.api.model;

/**
 * One part of an issue that changes on its own. Commands write parts, expectations name the parts
 * that must stand as they were seen, and a conflict or a refusal names the parts at fault.
 */
public sealed interface Part {

    /** The parts every issue has. */
    enum Own implements Part {
        /** The title. */
        TITLE,
        /** The text. */
        BODY,
        /** The issue type. */
        TYPE,
        /** Whether it is open, and why it was closed. */
        OPEN,
        /** The people it is assigned to. */
        ASSIGNEES,
        /** Its labels. */
        LABELS,
        /** The issue it is a part of. */
        PARENT,
        /** Its own parts, in their order. */
        CHILDREN,
        /** The issues it waits on. */
        BLOCKED_BY,
        /** Whether it is on the board. */
        ON_BOARD,
        /** Its column on the board. */
        COLUMN,
        /**
         * Its place in the board's order. A {@code Rank} writes it and a refusal names it, but it
         * is no part of a {@link Version} and no expectation names it: a place is one among the
         * other issues and moves when they do, so it is not the issue's own to stand or change.
         */
        RANK
    }

    /**
     * One board field's value.
     *
     * @param name the field
     */
    record BoardField(FieldName name) implements Part {}
}
