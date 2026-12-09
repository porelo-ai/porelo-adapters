package org.fuin.porelo.issues.api.view;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.ScopeRef;

/**
 * The open issues of a board's scopes that are no items of the board: the whole picture, never a
 * change. What changed among them later is answered by {@link View.ChangedSince}, whose token comes
 * with {@link BoardContent} and {@link Changes}.
 *
 * @param issues every such issue of the scopes that did not fail
 * @param failed the scopes whose list could not be read, each with why; what the caller held of
 *     them stands
 */
public record UnlistedContent(List<Issue> issues, Map<ScopeRef, Failure> failed) {

    /** Copies the collections. */
    public UnlistedContent {
        issues = List.copyOf(issues);
        failed = Map.copyOf(failed);
    }
}
