package org.fuin.porelo.issues.api;

import java.util.HashSet;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The bounds and checks an issue tracker adapter holds its answers and the issues it reads to: the
 * sizes of a page, a text and a cursor, the shape of a reference, and a tracker's words without the
 * token lent.
 */
public final class IssuesProtocol {

    /** The most repositories one {@code Unlisted} read names. */
    public static final int MAX_UNLISTED_SCOPES = 50;

    /** The most changes one board write carries. */
    public static final int MAX_BOARD_CHANGES = 100;

    /** The most references one read of board issues names. */
    public static final int MAX_BOARD_ISSUES = 100;

    /** The most bytes of text one issue, comment or page holds: 1 MiB. */
    public static final int MAX_TEXT_BYTES = 1024 * 1024;

    /** The most characters of a page cursor or a change token. */
    public static final int MAX_CURSOR_CHARACTERS = 256;

    private static final java.util.regex.Pattern REFERENCE =
            java.util.regex.Pattern.compile("[^\\s\\p{Z}\\p{Cntrl}:@,]{1,200}");

    private IssuesProtocol() {
        throw new UnsupportedOperationException("Constants");
    }

    /**
     * Returns a reference as the contract takes it: 1 to 200 characters, none of them white space,
     * a control character or one of {@code :@,}; never parsed.
     *
     * @param reference The tracker's own text for one issue.
     * @return It.
     * @throws IllegalArgumentException When it is none.
     */
    public static String reference(final String reference) {
        if (!isReference(reference)) {
            throw new IllegalArgumentException(
                    "An issue's reference is 1 to 200 characters without white space or :@,");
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

    /** {@return the count of a text's UTF-8 bytes, counted without copying it} */
    static long utf8Length(final String text) {
        long bytes = 0;
        for (int i = 0; i < text.length(); i++) {
            final char c = text.charAt(i);
            if (c < 0x80) {
                bytes++;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c)
                    && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                bytes += 4;
                i++;
            } else if (Character.isSurrogate(c)) {
                // An unpaired surrogate is written as one replacement byte.
                bytes++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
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
                bytes += utf8Length(text);
            }
        }
        return bytes <= MAX_TEXT_BYTES;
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
}
