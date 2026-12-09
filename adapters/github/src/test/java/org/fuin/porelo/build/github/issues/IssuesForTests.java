package org.fuin.porelo.build.github.issues;

import java.nio.file.Path;
import java.util.function.Consumer;

/** Makes the issues service for tests of other packages, its board copies kept in a test folder. */
public final class IssuesForTests {

    private IssuesForTests() {}

    /**
     * Makes the service.
     *
     * @param calls Makes one call's clients.
     * @param pace The pace of GitHub's rate limit.
     * @param log Takes each board read's line.
     * @param copies The folder the board copies are kept in, never the user's own cache.
     * @return The service.
     */
    public static GitHubIssues make(
            final IssueCall.Maker calls,
            final Pace pace,
            final Consumer<String> log,
            final Path copies) {
        return new GitHubIssues(
                calls, pace, new BoardChanges(pace), log, new BoardCopyFiles(copies));
    }
}
