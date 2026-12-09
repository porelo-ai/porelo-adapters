package org.fuin.porelo.issues.api;

import java.util.List;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * What an issue tracker adapter implements to serve the issues service: issues read, created,
 * edited and commented on, and a scope's board read and written.
 *
 * <p>Served over {@link IssuesProtocol#INTERFACE} when the adapter's describe names the issues
 * service, beside its other services or alone. Function {@code read} is mandatory; every other
 * function is optional: one the describe leaves out keeps its default, which answers {@link
 * FunctionNotSupported}, and the server answers a call to it without calling. Every write is sent
 * once; one sent with no answer saying whether it was made throws {@link ForgeIssuesRefused} with
 * {@link ForgeIssuesRefused.Reason#WRITE_OUTCOME_UNKNOWN}. Each method throws {@link
 * ForgeIssuesRefused} when the tracker would not answer; anything else it throws is answered as the
 * interface's {@code Failed}, so its message never holds the token.
 */
public interface IssuesReader {

    /**
     * Returns one issue; function {@code read}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param reference The tracker's own text for the issue.
     * @return The issue.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    TrackerIssue issue(ForgeAccess access, String reference);

    /**
     * Creates an issue in a scope and places it on the scope's board with the values given;
     * function {@code create}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param scope The tracker's container of issues.
     * @param issue The issue to create.
     * @return The issue as read back.
     * @throws ForgeIssuesRefused When the tracker would not create it; {@link
     *     ForgeIssuesRefused#refused} with the reference made when a step failed after the issue
     *     exists.
     */
    default TrackerIssue create(
            final ForgeAccess access, final String scope, final NewIssue issue) {
        throw new FunctionNotSupported("create");
    }

    /**
     * Changes an issue at the version read; function {@code edit}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param reference The issue.
     * @param changes The members it sets.
     * @param version The version read.
     * @return The issue as read back.
     * @throws ForgeIssuesRefused With {@link ForgeIssuesRefused#conflict} when it changed since
     *     version, {@link ForgeIssuesRefused#refused} for a member the tracker cannot hold; nothing
     *     is written in either case.
     */
    default TrackerIssue edit(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        throw new FunctionNotSupported("edit");
    }

    /**
     * Posts a Markdown comment to an issue; function {@code comment}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param reference The issue.
     * @param text The comment's Markdown text.
     * @return The comment posted.
     * @throws ForgeIssuesRefused When the tracker would not post it.
     */
    default IssueComment comment(
            final ForgeAccess access, final String reference, final String text) {
        throw new FunctionNotSupported("comment");
    }

    /**
     * Returns one page of an issue's comments, oldest first; function {@code comment}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param reference The issue.
     * @param cursor Where the page starts; {@code null} for the first.
     * @return The page.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    default CommentPage issueComments(
            final ForgeAccess access, final String reference, final @Nullable String cursor) {
        throw new FunctionNotSupported("comment");
    }

    /**
     * Returns one page of the issues on a scope's board, or of the scope's open issues not on its
     * board; function {@code board}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param scope The tracker's container of issues.
     * @param which The board, or the open issues not on it.
     * @param board For {@link BoardSide#UNLISTED}, the scope of the board they are not on; ignored
     *     for {@link BoardSide#BOARD}.
     * @param cursor Where the page starts; {@code null} for the first.
     * @param since A read's change token, asked with on a first page; {@code null} for none.
     * @return The page.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    default IssuePage board(
            final ForgeAccess access,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        throw new FunctionNotSupported("board");
    }

    /**
     * Returns one page of the open issues not on a board, of several repositories in one read;
     * function {@code board}. Each repository's list comes out on its own on the last page:
     * unchanged, a delta, whole, or refused without failing the others.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param board The scope of the board the issues are not on.
     * @param scopes 1 to {@link IssuesProtocol#MAX_UNLISTED_SCOPES} distinct repository scopes.
     * @param since Each scope's change token its list last answered; a scope absent for none.
     * @param cursor Where the page starts; {@code null} for the first.
     * @return The page.
     * @throws ForgeIssuesRefused When the tracker would not answer for the board.
     */
    default UnlistedPage unlisted(
            final ForgeAccess access,
            final String board,
            final java.util.List<String> scopes,
            final java.util.Map<String, String> since,
            final @Nullable String cursor) {
        throw new FunctionNotSupported("board");
    }

    /**
     * Returns issues of a scope's board by their references, each with its board values as {@link
     * #board} answers them; function {@code board}.
     *
     * <p>The server has checked the references before the call: 1 to {@link
     * IssuesProtocol#MAX_BOARD_ISSUES}, each a reference and none repeated. The answer may be
     * shorter than asked when the next issue would take it past {@link
     * IssuesProtocol#MAX_TEXT_BYTES}; it then holds at least one, and the caller asks again for the
     * rest.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param scope The board's scope, as in {@link #board}.
     * @param references The issues, in the order asked.
     * @return The leading issues in the order asked, {@code null} where the tracker has no such
     *     issue.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    default List<@Nullable TrackerIssue> boardIssues(
            final ForgeAccess access, final String scope, final List<String> references) {
        throw new FunctionNotSupported("board");
    }

    /**
     * Writes up to 100 changes to a scope's board, each sent once and in order; function {@code
     * board}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param scope The tracker's container of issues.
     * @param changes The changes.
     * @return Each change's outcome, in the same order.
     * @throws ForgeIssuesRefused When the tracker would not answer at all.
     */
    default List<BoardOutcome> boardWrite(
            final ForgeAccess access, final String scope, final List<BoardChange> changes) {
        throw new FunctionNotSupported("board");
    }

    /**
     * Returns the scope's labels, every page read; function {@code labels}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param scope The tracker's container of issues.
     * @return Its labels.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    default List<IssueLabel> labels(final ForgeAccess access, final String scope) {
        throw new FunctionNotSupported("labels");
    }

    /**
     * Adds a label to the scope, or answers the one already there by that name; function {@code
     * labels}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param scope The tracker's container of issues.
     * @param label The label.
     * @return Whether this call added it.
     * @throws ForgeIssuesRefused When the tracker would not add it.
     */
    default boolean addLabel(final ForgeAccess access, final String scope, final IssueLabel label) {
        throw new FunctionNotSupported("labels");
    }

    /**
     * Deletes the scope's label of that name, which every issue carrying it loses; function {@code
     * label-edit}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param scope The tracker's container of issues.
     * @param name The label's name.
     * @return Whether this call deleted it; {@code false} when the scope has no label of that name.
     * @throws ForgeIssuesRefused When the tracker would not delete it.
     */
    default boolean deleteLabel(final ForgeAccess access, final String scope, final String name) {
        throw new FunctionNotSupported("label-edit");
    }

    /**
     * Updates the scope's label of that name, which every issue carrying it keeps; function {@code
     * label-edit}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param scope The tracker's container of issues.
     * @param name The label's name.
     * @param changes The members to set.
     * @return The label as the tracker holds it after the write; {@code null} when the scope has no
     *     label of that name.
     * @throws ForgeIssuesRefused When the tracker would not update it; a new name the scope already
     *     has is {@link ForgeIssuesRefused.Reason#REFUSED} for the field {@code name}.
     */
    default @Nullable IssueLabel updateLabel(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        throw new FunctionNotSupported("label-edit");
    }

    /**
     * Returns the account the lent token stands for; function {@code account}.
     *
     * @param access The tracker's API and the token lent for this call.
     * @return The account.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    default ReviewAccount account(final ForgeAccess access) {
        throw new FunctionNotSupported("account");
    }

    /**
     * Returns how the tracker grants a token to a person's sign-in; function {@code sign-in}.
     *
     * @param api The tracker's address.
     * @param clientId The client's public id from the person's settings; {@code null} for none.
     * @return The grant.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    default SignInGrant signIn(final String api, final @Nullable String clientId) {
        throw new FunctionNotSupported("sign-in");
    }
}
