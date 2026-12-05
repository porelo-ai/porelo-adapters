package org.fuin.porelo.build.review;

import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Whether a repository a forge answered is the fork of an upstream in the token's own account, the
 * one rule both adapters hold a fork answer to: a fork whose owner is the account and whose parent
 * is the upstream, and nothing else, so a same-network fork of another parent never passes.
 */
public final class ForkCheck {

    private ForkCheck() {}

    /**
     * Judges an answer.
     *
     * @param fullName The answer's {@code owner/name}.
     * @param fork Whether the forge shows it a fork.
     * @param parent The parent's {@code owner/name}, or {@code null} when the forge names none.
     * @param login The login of the account the token stands for.
     * @param upstream The upstream's {@code owner/name}.
     * @return Whether it is the account's fork of the upstream.
     */
    public static boolean isForkOf(
            @Nullable String fullName,
            @Nullable Boolean fork,
            @Nullable String parent,
            String login,
            String upstream) {
        if (fullName == null || !Boolean.TRUE.equals(fork) || parent == null) {
            return false;
        }
        final int slash = fullName.indexOf('/');
        return slash > 0
                && fullName.substring(0, slash)
                        .toLowerCase(Locale.ROOT)
                        .equals(login.toLowerCase(Locale.ROOT))
                && parent.toLowerCase(Locale.ROOT).equals(upstream.toLowerCase(Locale.ROOT));
    }

    /**
     * Whether the fork carries the upstream's own name, as a fork made now does; one under another
     * name is an older fork that was renamed.
     *
     * @param fullName The fork's {@code owner/name}.
     * @param name The upstream's name.
     * @return Whether the names are the same, without regard to case.
     */
    public static boolean sameName(String fullName, String name) {
        return fullName.substring(fullName.indexOf('/') + 1).equalsIgnoreCase(name);
    }
}
