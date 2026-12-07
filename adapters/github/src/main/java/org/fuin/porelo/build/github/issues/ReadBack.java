package org.fuin.porelo.build.github.issues;

import org.fuin.porelo.issues.api.TrackerIssue;
import org.jspecify.annotations.Nullable;

/**
 * Reads an issue as the issues service answers it, so a write answers what it wrote as read back.
 */
@FunctionalInterface
interface ReadBack {

    /**
     * Reads one issue with its fields.
     *
     * @param call The call it belongs to.
     * @param issue The issue.
     * @param board The project whose item values join its fields, or null for its own fields only.
     * @return The issue as GitHub holds it now, its version included.
     */
    TrackerIssue read(IssueCall call, References.Issue issue, References.@Nullable Project board);
}
