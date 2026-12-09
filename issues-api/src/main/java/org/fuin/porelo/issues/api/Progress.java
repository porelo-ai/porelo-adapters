package org.fuin.porelo.issues.api;

/** Told how far a long read has come, for a caller that shows it. */
@FunctionalInterface
public interface Progress {

    /** Tells nobody. */
    Progress NONE = issues -> {};

    /**
     * Tells how many issues are read so far.
     *
     * @param issues the count, never falling
     */
    void read(int issues);
}
