package org.fuin.porelo.build.http.directory;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.ReachableRepository;
import org.jspecify.annotations.Nullable;

/** The pages of the repositories a token reaches, whose cursor is a forge's page number. */
public final class ReachedPages {

    /** How many repositories are asked for at once, the most Forgejo gives by default. */
    public static final int SIZE = 50;

    private static final Pattern CURSOR = Pattern.compile("[1-9][0-9]{0,5}");

    /** The last page a cursor names; no cursor beyond it is ever given. */
    private static final int LAST = 999_999;

    private ReachedPages() {}

    /**
     * Returns the page a cursor names.
     *
     * @param cursor The cursor, or {@code null} for the first page.
     * @return Its number, from 1.
     * @throws DirectoryFailure Failed, when the cursor is none an adapter gave.
     */
    public static int number(final @Nullable String cursor) {
        if (cursor == null) {
            return 1;
        }
        if (!CURSOR.matcher(cursor).matches()) {
            throw new DirectoryFailure(
                    DirectoryFailure.Kind.FAILED, "cursor: none this adapter gave");
        }
        return Integer.parseInt(cursor);
    }

    /**
     * Returns the answer for a page read. No forge filters this list by name, so the search is
     * applied here, and a page may hold no row and still name the next.
     *
     * @param number The page's number.
     * @param more Whether the forge has another page.
     * @param read Every repository of the page.
     * @param search What the full name holds, case ignored, or {@code null} for every repository.
     * @return The matching repositories and the next page's cursor, {@code null} after the last.
     */
    public static ReachablePage answer(
            final int number,
            final boolean more,
            final List<ReachableRepository> read,
            final @Nullable String search) {
        final String wanted = search == null ? "" : search.toLowerCase(Locale.ROOT);
        final List<ReachableRepository> matching =
                read.stream()
                        .filter(each -> each.fullName().toLowerCase(Locale.ROOT).contains(wanted))
                        .toList();
        return new ReachablePage(
                matching, more && number < LAST ? Integer.toString(number + 1) : null);
    }
}
