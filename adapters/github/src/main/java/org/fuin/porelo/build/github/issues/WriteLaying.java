package org.fuin.porelo.build.github.issues;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Where a run of writes lays what it wrote, so the adapter's board copy holds it without a read of
 * its own and the next look asks GitHub only for what others changed.
 */
public interface WriteLaying {

    /** Lays nothing: the caller keeps no copy. */
    WriteLaying NONE =
            new WriteLaying() {
                @Override
                public void laid(
                        final List<String> references,
                        final List<BoardIssueReads.@Nullable Placed> placed,
                        final @Nullable ProjectFieldsRead look,
                        final @Nullable BoardBefore before) {}

                @Override
                public void unsure(final List<String> references) {}
            };

    /**
     * Lays issues as the run's writes left them.
     *
     * @param references The issues.
     * @param placed Each as the writes left it, in order; null where GitHub shows none.
     * @param look The board's fields at the time GitHub gave the last write, which the copy keeps
     *     as its own; null when that time is not known.
     * @param before The board as a look found it right before the writes; null when none did.
     */
    void laid(
            List<String> references,
            List<BoardIssueReads.@Nullable Placed> placed,
            @Nullable ProjectFieldsRead look,
            @Nullable BoardBefore before);

    /**
     * Names issues a write may have changed whose state the run does not know, so the copy reads
     * them by name before it answers them.
     *
     * @param references The issues.
     */
    void unsure(List<String> references);

    /**
     * The board's fields as the copy the run is laid on holds them, so the run need not read them
     * anew; null when no copy holds the board.
     *
     * @return The fields, or null.
     */
    default @Nullable ProjectFieldsRead kept() {
        return null;
    }
}
