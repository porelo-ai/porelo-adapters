package org.fuin.porelo.issues.api.view;

/** The issues around a named issue that a rule reads with it. */
public enum Related {
    /** Its parent. */
    PARENT,
    /** Its own parts. */
    CHILDREN,
    /** Its parent's other parts. */
    SIBLINGS,
    /** The issues it waits on, and those they wait on, to the end. */
    BLOCKERS
}
