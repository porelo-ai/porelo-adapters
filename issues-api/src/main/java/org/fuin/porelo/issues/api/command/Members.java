package org.fuin.porelo.issues.api.command;

import java.util.List;

/**
 * What a command makes of a list an issue keeps - its labels, assignees, blockers or parts. A
 * caller that knows the whole list names it; one that only adds or removes says just that and needs
 * no read for it. Either way the implementation writes only what differs.
 *
 * @param <T> what the list holds
 */
public sealed interface Members<T> {

    /**
     * The whole list, in its order where the tracker keeps one.
     *
     * @param all every member the issue has afterwards
     * @param <T> what the list holds
     */
    record Exactly<T>(List<T> all) implements Members<T> {

        /** Copies the list. */
        public Exactly {
            all = List.copyOf(all);
        }
    }

    /**
     * Members added and removed; every other member stays.
     *
     * @param added the members the issue has afterwards
     * @param removed the members the issue no longer has afterwards
     * @param <T> what the list holds
     */
    record Changed<T>(List<T> added, List<T> removed) implements Members<T> {

        /** Copies the lists. */
        public Changed {
            added = List.copyOf(added);
            removed = List.copyOf(removed);
        }
    }

    /**
     * Adds one member.
     *
     * @param added the member
     * @param <T> what the list holds
     * @return the change
     */
    static <T> Members<T> add(final T added) {
        return new Changed<>(List.of(added), List.of());
    }

    /**
     * Removes one member.
     *
     * @param removed the member
     * @param <T> what the list holds
     * @return the change
     */
    static <T> Members<T> remove(final T removed) {
        return new Changed<>(List.of(), List.of(removed));
    }
}
