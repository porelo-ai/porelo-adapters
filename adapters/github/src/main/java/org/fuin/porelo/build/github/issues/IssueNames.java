package org.fuin.porelo.build.github.issues;

import java.util.Locale;
import java.util.regex.Pattern;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * The names people of one GitHub board give an issue, made from GitHub's full name {@code
 * <owner>/<repository>#<number>} and turned back into it. The adapter keeps GitHub's full name
 * everywhere inside; only what a caller sends or is answered goes through here.
 *
 * <p>For issue 502 of {@code acme/app} on a board of {@code acme} they are the reference {@code
 * app#502}, the sort key {@code app#0000000502}, the short name {@code #502} and the mention {@code
 * acme/app#502}. An issue of another owner keeps the owner in its reference and sort key, so no two
 * issues share one. A repository's name is in lower case in all of them, since GitHub takes any.
 */
public final class IssueNames {

    /** As many digits as the largest number GitHub gives, an int. */
    private static final int DIGITS = 10;

    /**
     * What a repository's name may look like to stand without its owner: an id of the board starts
     * with a letter or a digit and holds no two dots in a row.
     */
    private static final Pattern PLAIN = Pattern.compile("(?!.*\\.\\.)[a-z0-9][a-z0-9._-]*");

    private final String owner;

    /**
     * Names the issues of a board.
     *
     * @param owner The board's owner, as the board's address writes it.
     */
    public IssueNames(final String owner) {
        this.owner = owner;
    }

    /**
     * Returns the id people of the board see.
     *
     * @param full GitHub's full name of the issue.
     * @return It, such as {@code app#502}, or {@code other/repo#12} for another owner's.
     */
    public String reference(final String full) {
        return scope(full) + full.substring(full.lastIndexOf('#'));
    }

    /**
     * Returns the text that sorts the board's issues by repository and then by number.
     *
     * @param full GitHub's full name of the issue.
     * @return It: {@code #} sorts before every character a repository's name holds.
     */
    public String sortKey(final String full) {
        final String number = full.substring(full.lastIndexOf('#') + 1);
        return scope(full) + "#" + "0".repeat(Math.max(0, DIGITS - number.length())) + number;
    }

    /**
     * Returns the shortest name inside the project.
     *
     * @param full GitHub's full name of the issue.
     * @return It, such as {@code #502}.
     */
    public String shortName(final String full) {
        return full.substring(full.lastIndexOf('#'));
    }

    /**
     * Returns how a commit message names the issue so that GitHub finds it.
     *
     * @param full GitHub's full name of the issue.
     * @return It, the board's owner written as in the board's address.
     */
    public String mention(final String full) {
        final int slash = full.indexOf('/');
        final String of = full.substring(0, slash);
        final String mention =
                (of.equalsIgnoreCase(owner) ? owner : lower(of)) + lower(full.substring(slash));
        // No mention holds two dots in a row; one issue of such a repository, which then links
        // nothing in a commit, must not end the read of its whole board.
        return mention.replace("..", ".%2E");
    }

    /**
     * Turns a reference a caller names back into GitHub's full name.
     *
     * @param reference The reference.
     * @return It; null when the text is not the one name {@link #reference} gives an issue, so it
     *     names none.
     */
    public @Nullable String full(final String reference) {
        final int hash = reference.lastIndexOf('#');
        final int slash = reference.indexOf('/');
        final String full = slash < 0 || slash > hash ? owner + "/" + reference : reference;
        try {
            References.issue(full);
        } catch (final ForgeIssuesRefused e) {
            return null;
        }
        return reference(full).equals(reference) ? full : null;
    }

    /** The repository, with its owner where the name alone would not do. */
    private String scope(final String full) {
        final int slash = full.indexOf('/');
        final String repository = lower(full.substring(slash + 1, full.lastIndexOf('#')));
        final String of = full.substring(0, slash);
        return of.equalsIgnoreCase(owner) && PLAIN.matcher(repository).matches()
                ? repository
                : lower(of) + "/" + repository;
    }

    private static String lower(final String text) {
        return text.toLowerCase(Locale.ROOT);
    }
}
