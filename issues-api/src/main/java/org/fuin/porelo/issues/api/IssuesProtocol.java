package org.fuin.porelo.issues.api;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * The issues contract between Porelo and an issue tracker adapter, served on the adapter's one
 * socket beside its other services or alone: issues read, created, edited and commented on, and a
 * scope's board read and written.
 */
public final class IssuesProtocol {

    /** Varlink interface both sides implement. */
    public static final String INTERFACE = IssuesContract.ISSUES.varlinkInterface();

    /**
     * Version of this contract; raised when a change would make an older Porelo misread a newer
     * adapter, or the reverse.
     */
    public static final int VERSION = IssuesContract.ISSUES.version();

    /** Answers the account the lent token stands for. */
    public static final String ACCOUNT = INTERFACE + ".Account";

    /** Answers how the tracker grants a token to a person's sign-in. */
    public static final String SIGN_IN = INTERFACE + ".SignIn";

    /** Reads one issue. */
    public static final String ISSUE = INTERFACE + ".Issue";

    /** Creates an issue and places it on the scope's board. */
    public static final String CREATE = INTERFACE + ".Create";

    /** Changes an issue at the version read. */
    public static final String EDIT = INTERFACE + ".Edit";

    /** Posts a comment to an issue. */
    public static final String COMMENT = INTERFACE + ".Comment";

    /** Reads one page of an issue's comments. */
    public static final String COMMENTS = INTERFACE + ".Comments";

    /** Reads a scope's labels. */
    public static final String LABELS = INTERFACE + ".Labels";

    /** Adds a label to a scope. */
    public static final String ADD_LABEL = INTERFACE + ".AddLabel";

    /** Deletes a scope's label. */
    public static final String DELETE_LABEL = INTERFACE + ".DeleteLabel";

    /** Updates a scope's label. */
    public static final String UPDATE_LABEL = INTERFACE + ".UpdateLabel";

    /** Reads one page of a scope's board. */
    public static final String BOARD = INTERFACE + ".Board";

    /** Reads one page of the open issues not on a board, of several repositories. */
    public static final String UNLISTED = INTERFACE + ".Unlisted";

    /** The most repositories one {@code Unlisted} read names. */
    public static final int MAX_UNLISTED_SCOPES = 50;

    /** Reads issues of a scope's board by their references. */
    public static final String BOARD_ISSUES = INTERFACE + ".BoardIssues";

    /** Writes changes to a scope's board. */
    public static final String BOARD_WRITE = INTERFACE + ".BoardWrite";

    /** The error of a call needing a function the adapter does not serve. */
    public static final String NOT_SUPPORTED = INTERFACE + "." + FunctionNotSupported.ERROR;

    /** The most changes one board write carries. */
    public static final int MAX_BOARD_CHANGES = 100;

    /** The most references one read of board issues names. */
    public static final int MAX_BOARD_ISSUES = 100;

    /** The most bytes of text one issue, comment or page holds: 1 MiB. */
    public static final int MAX_TEXT_BYTES = 1024 * 1024;

    /** The most characters of a page cursor or a change token. */
    public static final int MAX_CURSOR_CHARACTERS = 256;

    private static final java.util.regex.Pattern REFERENCE =
            java.util.regex.Pattern.compile("[A-Za-z0-9_./#:-]{1,64}");

    private IssuesProtocol() {
        throw new UnsupportedOperationException("Constants");
    }

    /**
     * Returns a reference as the contract takes it: 1 to 64 characters of letters, digits and
     * {@code -_./#:}, never parsed.
     *
     * @param reference The tracker's own text for one issue.
     * @return It.
     * @throws IllegalArgumentException When it is none.
     */
    public static String reference(final String reference) {
        if (!isReference(reference)) {
            throw new IllegalArgumentException(
                    "An issue's reference is 1 to 64 letters, digits and -_./#:");
        }
        return reference;
    }

    /** The most characters of a version a {@code Conflict} names. */
    static final int MAX_VERSION_CHARACTERS = 256;

    /** The most characters of a field a {@code Refused} names. */
    static final int MAX_FIELD_CHARACTERS = 128;

    /** The most characters of a tracker's words a rate limit carries; longer ones are cut. */
    static final int MAX_DETAIL_CHARACTERS = 512;

    /**
     * Returns a tracker's words as a refusal may carry them: the token taken out, cut to {@link
     * #MAX_DETAIL_CHARACTERS}, and none at all when what is left is no plain text.
     *
     * @param text The words, or null.
     * @param token The call's token, or null.
     * @return The words, or null.
     */
    static @Nullable String detail(final @Nullable String text, final @Nullable String token) {
        if (text == null) {
            return null;
        }
        String scrubbed = scrubbed(text, token == null ? "" : token).strip();
        if (scrubbed.length() > MAX_DETAIL_CHARACTERS) {
            scrubbed = scrubbed.substring(0, MAX_DETAIL_CHARACTERS);
        }
        return !scrubbed.isEmpty() && isPlain(scrubbed, MAX_DETAIL_CHARACTERS) ? scrubbed : null;
    }

    /**
     * Tells whether a text is a reference as the contract takes it.
     *
     * @param text The text.
     * @return Whether it is 1 to 64 letters, digits and {@code -_./#:}.
     */
    static boolean isReference(final @Nullable String text) {
        return text != null && REFERENCE.matcher(text).matches();
    }

    /**
     * Tells whether a page cursor or a change token is one the contract allows.
     *
     * @param text The cursor.
     * @return Whether it is plain text of 1 to 256 characters.
     */
    static boolean isCursor(final String text) {
        return isPlain(text, MAX_CURSOR_CHARACTERS);
    }

    /**
     * Tells whether the references of one read of board issues are ones the contract takes: 1 to
     * {@link #MAX_BOARD_ISSUES} of them, none repeated. Each one's shape is checked apart, with
     * {@link #isReference(String)}.
     *
     * @param references The references.
     * @return Whether their number is within the bound and none is repeated.
     */
    static boolean isBoardIssuesCount(final List<String> references) {
        return !references.isEmpty()
                && references.size() <= MAX_BOARD_ISSUES
                && new HashSet<>(references).size() == references.size();
    }

    /**
     * Tells whether a text is within a bound and free of control characters.
     *
     * @param text The text.
     * @param most The most characters it may have.
     * @return {@code true} when it is not blank, at most {@code most} long and has no control
     *     character.
     */
    static boolean isPlain(final String text, final int most) {
        if (text.isBlank() || text.length() > most) {
            return false;
        }
        for (int i = 0; i < text.length(); i++) {
            if (Character.isISOControl(text.charAt(i))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns a text with the lent token replaced by {@code [token]}.
     *
     * @param text The text.
     * @param token The token lent for the call; empty when none was.
     * @return The text without the token.
     */
    static String scrubbed(final String text, final String token) {
        return token.isEmpty() ? text : text.replace(token, "[token]");
    }

    /**
     * Tells whether texts together fit the contract's bound of one issue's or comment's text.
     *
     * @param texts The texts; {@code null} counts as none.
     * @return Whether their UTF-8 bytes are at most 1 MiB.
     */
    static boolean fits(final @Nullable String... texts) {
        long bytes = 0;
        for (final String text : texts) {
            if (text != null) {
                bytes += text.getBytes(StandardCharsets.UTF_8).length;
            }
        }
        return bytes <= MAX_TEXT_BYTES;
    }

    /**
     * Tells whether an issue to create holds to the contract's bounds: its text, its parent and the
     * issues it waits for.
     *
     * @param issue The issue.
     * @return Whether it does.
     */
    static boolean holds(final NewIssue issue) {
        return fits(issue.title(), issue.body())
                && (issue.parent() == null || isReference(issue.parent()))
                && issue.blockedBy().stream().allMatch(IssuesProtocol::isReference);
    }

    /**
     * Tells whether an edit's changes hold to the contract's bounds: their text and every reference
     * they name, a parent of {@code ""} taking the issue from its parent.
     *
     * @param changes The changes.
     * @return Whether they do.
     */
    static boolean holds(final IssueChanges changes) {
        return fits(changes.title(), changes.body())
                && (changes.parent() == null
                        || changes.parent().isEmpty()
                        || isReference(changes.parent()))
                && (changes.children() == null
                        || changes.children().stream().allMatch(IssuesProtocol::isReference))
                && (changes.blockedBy() == null
                        || changes.blockedBy().stream().allMatch(IssuesProtocol::isReference));
    }

    /**
     * Tells whether an issue answered holds to the contract's bounds: its text and every reference
     * it names.
     *
     * @param issue The issue.
     * @return Whether it does.
     */
    static boolean holds(final TrackerIssue issue) {
        return fits(issue.title(), issue.body())
                && isReference(issue.reference())
                && (issue.parent() == null || isReference(issue.parent()))
                && issue.children().stream().allMatch(IssuesProtocol::isReference)
                && issue.blockedBy().stream().allMatch(IssuesProtocol::isReference);
    }

    /**
     * Returns a refusal's fully qualified error name.
     *
     * @param reason One of {@link ForgeIssuesRefused.Reason}.
     * @return The name on the wire.
     */
    static String error(final ForgeIssuesRefused.Reason reason) {
        return INTERFACE + "." + reason.wire();
    }
}
