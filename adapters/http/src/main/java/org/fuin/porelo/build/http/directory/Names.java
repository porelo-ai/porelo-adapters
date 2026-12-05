package org.fuin.porelo.build.http.directory;

import java.util.regex.Pattern;
import org.fuin.porelo.build.http.RepositoryAddress;

/** The names a call passes on to a forge, checked before any request is made. */
public final class Names {

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private Names() {}

    /**
     * Checks a name a forge takes in a path.
     *
     * @param value The name.
     * @param parameter The parameter it came in, for the refusal's words.
     * @return The name.
     * @throws DirectoryFailure Failed, naming the parameter and never its value.
     */
    public static String name(String value, String parameter) {
        if (!RepositoryAddress.validName(value)) {
            throw refused(parameter + ": not a name the forge takes");
        }
        return value;
    }

    /**
     * Reads a repository's https or ssh address, which must lie on the instance's own host: a token
     * is never meant for a repository of another host.
     *
     * @param address The address, such as {@code git@forge:owner/name.git} or {@code
     *     https://forge/owner/name}.
     * @param webRoot The instance's web root, {@code https://host[:port][/prefix]/}.
     * @return Its owner and name.
     * @throws DirectoryFailure Failed, when it is none or names another host.
     */
    public static RepositoryAddress repository(String address, String webRoot) {
        try {
            return RepositoryAddress.parse(address, webRoot);
        } catch (IllegalArgumentException ex) {
            throw refused("repository: " + ex.getMessage());
        }
    }

    private static DirectoryFailure refused(String words) {
        return new DirectoryFailure(DirectoryFailure.Kind.FAILED, words);
    }

    /**
     * Whether a text is a full commit id.
     *
     * @param text The text.
     * @return Whether it is 40 or 64 lowercase hex digits.
     */
    public static boolean commit(String text) {
        return COMMIT.matcher(text).matches();
    }
}
