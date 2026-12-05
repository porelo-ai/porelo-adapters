package org.fuin.porelo.build.review;

import java.util.Locale;

/**
 * The state a pull request is listed in. A forge lists {@code merged} and {@code closed} together
 * as closed, so the two are told apart by whether the forge shows it merged.
 */
public enum PullState {
    /** Not decided yet. */
    OPEN,
    /** Closed and merged. */
    MERGED,
    /** Closed without being merged. */
    CLOSED;

    /**
     * Returns the state as the contract spells it.
     *
     * @return Name, such as {@code merged}.
     */
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /**
     * Returns the state a forge's open flag and merge flag stand for.
     *
     * @param open Whether the forge shows it open.
     * @param merged Whether the forge shows it merged.
     * @return The state.
     */
    public static PullState of(boolean open, boolean merged) {
        if (open) {
            return OPEN;
        }
        return merged ? MERGED : CLOSED;
    }

    /**
     * Returns the state the forge's own list is asked for: {@code open} for open, {@code closed}
     * for merged and closed alike, which the caller filters.
     *
     * @return The forge's word.
     */
    public String forgeList() {
        return this == OPEN ? "open" : "closed";
    }
}
