package org.fuin.porelo.issues.api.view;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;

/**
 * Issues read by name, with the issues around them that were asked for.
 *
 * @param issues every issue read, the named and the related, by reference
 * @param missing the named issues the tracker does not show
 */
public record IssueSet(Map<IssueRef, Issue> issues, List<IssueRef> missing) {

    /** Copies the collections. */
    public IssueSet {
        issues = Map.copyOf(issues);
        missing = List.copyOf(missing);
    }

    /**
     * Answers one issue of the set.
     *
     * @param ref its reference
     * @return the issue, or empty when it was not read
     */
    public Optional<Issue> issue(final IssueRef ref) {
        return Optional.ofNullable(issues.get(ref));
    }
}
