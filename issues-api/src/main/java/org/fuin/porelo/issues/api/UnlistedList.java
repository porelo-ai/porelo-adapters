package org.fuin.porelo.issues.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * How one repository's list of open issues not on a board came out in an {@link
 * IssuesReader#unlisted} read, answered on its last page.
 *
 * @param scope The repository's scope, as asked.
 * @param unchanged Whether the list is unchanged since the token asked with; none of its issues is
 *     answered.
 * @param delta Whether only its issues changed since the token are answered.
 * @param gone In a delta, its references that left the list since the token: closed, put on the
 *     board, deleted or moved.
 * @param changes The list's new change token; {@code null} when refused.
 * @param refused The tracker's reason when this list alone could not be read; the caller keeps what
 *     it holds of it and its earlier token.
 */
public record UnlistedList(
        String scope,
        boolean unchanged,
        boolean delta,
        List<String> gone,
        @Nullable String changes,
        @Nullable String refused) {

    /**
     * Copies the list and refuses outcomes that cannot stand together.
     *
     * @param scope The scope.
     * @param unchanged Whether unchanged.
     * @param delta Whether a delta.
     * @param gone The gone references.
     * @param changes The new token, or {@code null}.
     * @param refused The reason, or {@code null}.
     */
    public UnlistedList {
        if (scope.isBlank()) {
            throw new IllegalArgumentException("a list names its scope");
        }
        gone = Answers.list(gone, "gone");
        for (final String each : gone) {
            IssuesProtocol.reference(each);
        }
        changes = Answers.cursor(changes);
        if (unchanged && delta) {
            throw new IllegalArgumentException("a list is unchanged or answers a delta, not both");
        }
        if (!delta && !gone.isEmpty()) {
            throw new IllegalArgumentException("only a delta answers gone references");
        }
        if ((refused == null) == (changes == null)) {
            throw new IllegalArgumentException("a list answers a token or is refused");
        }
        if (refused != null && (unchanged || delta)) {
            throw new IllegalArgumentException("a refused list answers nothing else");
        }
    }
}
