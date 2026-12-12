package org.fuin.porelo.issues.api.view;

import java.util.List;
import java.util.Set;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.Comment;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.Schema;
import org.fuin.porelo.issues.api.model.ScopeRef;

/**
 * One thing a caller wants read, said as what it needs and never as a request to the tracker. Every
 * view is answered whole.
 *
 * <p>The views of the board answer from the implementation's cache of it: {@link WholeBoard} and
 * {@link ChangedSince} bring the cache up to date first, {@link Reload} throws the cache away and
 * reads the board anew, and {@link Unlisted}, {@link Issues} and {@link BoardSchema} answer an
 * issue or a field as the cache holds it, as fresh as the last refresh or write that took it.
 *
 * @param <R> the view's answer
 */
public sealed interface View<R> {

    /**
     * What the board is made of: its columns, fields and scopes, and what the tracker offers,
     * answered from the fields in the cache.
     */
    record BoardSchema() implements View<Schema> {}

    /**
     * The whole board, for every whole read but a person's reload: the cache brought up to date by
     * a soft refresh answers it, with a token that is the cache time of that answer. Only a cache
     * that holds nothing, or one whose data structures changed version, is read anew first, as
     * {@link Reload} reads it. It covers the board's items, the open issues of the board's scopes
     * that are no items, and the issues off the board that an item waits on; {@link
     * Issue#onBoard()} tells them apart.
     */
    record WholeBoard() implements View<BoardContent> {}

    /**
     * The whole board read anew, for a reload a person asks for alone: the hard refresh throws the
     * cache away and reads every scope's issues, the board's items with their values, the board's
     * fields and the tracker's issue field definitions anew into it, and answers the board as
     * {@link WholeBoard} does, with a token that is the cache time of that read. A token from
     * before it is answered whole by {@link ChangedSince}.
     */
    record Reload() implements View<BoardContent> {}

    /**
     * The open issues of the board's scopes that are no items of the board, all of them, answered
     * from the cache: the whole picture, for opening a board. What changed among them later is
     * answered by {@link ChangedSince}.
     */
    record Unlisted() implements View<UnlistedContent> {}

    /**
     * Issues by name, with the issues around them a rule needs, answered from the cache; only an
     * issue the cache does not hold, or one an unclear write left, is read from the tracker.
     *
     * @param refs the issues
     * @param with the issues around each that are read as well
     */
    record Issues(List<IssueRef> refs, Set<Related> with) implements View<IssueSet> {

        /** Copies the collections. */
        public Issues {
            refs = List.copyOf(refs);
            with = Set.copyOf(with);
        }

        /**
         * The issues named alone.
         *
         * @param refs the issues
         */
        public Issues(final IssueRef... refs) {
            this(List.of(refs), Set.of());
        }
    }

    /**
     * What changed on the board since a token: the regular check for other people's changes, one
     * call for the whole poll. It covers what {@link WholeBoard} covers: the board's items, the
     * open issues of the board's scopes that are no items, and the issues off the board that an
     * item waits on; {@link Issue#onBoard()} tells them apart. It runs a soft refresh, one quick
     * check of the tracker and reads of only what moved, and then answers from the cache the issues
     * whose cache time is after the token's time, the issues that left after it, and a new token. A
     * token from before the last hard refresh, or one the implementation never gave, is answered
     * whole from the cache. The caller holds no base of its own to judge a change by.
     *
     * @param since the token of an earlier {@link BoardContent} or {@link Changes}, as the caller
     *     kept it
     */
    record ChangedSince(ChangeToken since) implements View<Changes> {}

    /**
     * An issue's comments, oldest first.
     *
     * @param issue the issue
     */
    record Comments(IssueRef issue) implements View<List<Comment>> {}

    /**
     * A scope's list of labels.
     *
     * @param scope the scope
     */
    record Labels(ScopeRef scope) implements View<List<Label>> {}
}
