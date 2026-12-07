package org.fuin.porelo.issues.api;

/** Which issues of a scope a board read answers. */
public enum BoardSide {
    /** The issues on the scope's board. */
    BOARD,
    /** The scope's open issues that are not on its board. */
    UNLISTED
}
