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
 * view is answered whole: an implementation reads as many pages as it takes.
 *
 * <p>No view answers an issue older than a read by name would answer it at that moment, and so
 * never older than an {@code execute} answered it before. Where a tracker's lists lag behind its
 * reads by name, the implementation knows it and reads such an issue by name, or, in {@link
 * ChangedSince}, leaves it for a later answer.
 *
 * @param <R> the view's answer
 */
public sealed interface View<R> {

    /** What the board is made of: its columns, fields and scopes, and what the tracker offers. */
    record BoardSchema() implements View<Schema> {}

    /**
     * The whole board: for opening a board and for a reload a person asks for. It covers the
     * board's items, the open issues of the board's scopes that are no items, and the issues off
     * the board that an item waits on; {@link Issue#onBoard()} tells them apart.
     */
    record WholeBoard() implements View<BoardContent> {}

    /**
     * The open issues of the board's scopes that are no items of the board, all of them: the whole
     * picture, for opening a board. What changed among them later is answered by {@link
     * ChangedSince}.
     */
    record Unlisted() implements View<UnlistedContent> {}

    /**
     * Issues by name, with the issues around them a rule needs. This is the read of every change:
     * it costs what the issues named cost, never what the board holds.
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
     * item waits on; {@link Issue#onBoard()} tells them apart. The implementation answers it from
     * its own copy of the board, which it alone keeps and brings up to date; the caller holds no
     * base of its own to judge a change by.
     *
     * @param since the token of an earlier {@link BoardContent} or {@link Changes}, as the caller
     *     kept it in memory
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
