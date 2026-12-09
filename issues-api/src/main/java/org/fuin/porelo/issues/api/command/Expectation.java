package org.fuin.porelo.issues.api.command;

import java.util.Set;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.Version;

/**
 * What must still stand at the tracker for a batch to be written: an issue, or some parts of it, as
 * the caller read it. The issue need not be one the batch writes, so a rule that was judged on
 * other issues - a blocker, a parent, a story's other issues - is guarded as well.
 *
 * <p>A batch is checked on exactly the expectations it carries. One without any is written over
 * whatever stands.
 *
 * @param issue the issue
 * @param seen its version as the caller read it
 *     <p>The whole issue is every part but {@link Part.Own#RANK}, and anything else the tracker
 *     counts as a change to it, a comment among them. An issue's place in the board's order is no
 *     part of its version on any tracker; a {@code Rank} before or after another issue is guarded
 *     by an expectation on that issue, such as its column.
 * @param parts the parts that must stand as they were at that version, never {@link Part.Own#RANK};
 *     empty for the whole issue
 */
public record Expectation(IssueRef issue, Version seen, Set<Part> parts) {

    /** Copies the parts; refuses the rank, which no version holds. */
    public Expectation {
        parts = Set.copyOf(parts);
        if (parts.contains(Part.Own.RANK)) {
            throw new IllegalArgumentException("An expectation never names the rank.");
        }
    }

    /**
     * Nothing about the issue changed since it was read.
     *
     * @param issue the issue
     * @param seen its version as read
     * @return the expectation
     */
    public static Expectation unchanged(final IssueRef issue, final Version seen) {
        return new Expectation(issue, seen, Set.of());
    }

    /**
     * The parts named stand as they were read; a change to any other part does not matter.
     *
     * @param issue the issue
     * @param seen its version as read
     * @param parts the parts
     * @return the expectation
     */
    public static Expectation unchanged(
            final IssueRef issue, final Version seen, final Part... parts) {
        if (parts.length == 0) {
            throw new IllegalArgumentException("An expectation of parts names a part.");
        }
        return new Expectation(issue, seen, Set.of(parts));
    }
}
