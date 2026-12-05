package org.fuin.porelo.build.http.admin;

import org.fuin.porelo.build.http.RepositoryAddress;

/** The checks of an administration call's arguments, made before any request. */
public final class Arguments {

    /** The most code points a deploy key's title holds. */
    static final int TITLE = 255;

    private Arguments() {}

    /**
     * Reads a repository's address.
     *
     * @param address The https or ssh address.
     * @param webRoot The instance's web root.
     * @return Owner and name.
     * @throws InvalidArgument When it is none.
     */
    public static RepositoryAddress repository(String address, String webRoot) {
        try {
            return RepositoryAddress.parse(address, webRoot);
        } catch (IllegalArgumentException ex) {
            throw new InvalidArgument("repository");
        }
    }

    /**
     * Checks a key's title: not blank, no control character, at most {@value #TITLE} code points.
     *
     * @param title The title.
     * @throws InvalidArgument When it is none.
     */
    public static void title(String title) {
        if (title.isBlank()
                || title.codePointCount(0, title.length()) > TITLE
                || title.codePoints()
                        .anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) {
            throw new InvalidArgument("title");
        }
    }

    /**
     * Checks a public key line.
     *
     * @param key The key.
     * @throws InvalidArgument When it is none.
     */
    public static void key(String key) {
        if (!KeyMaterial.valid(key)) {
            throw new InvalidArgument("key");
        }
    }

    /**
     * Reads a deploy key's id.
     *
     * @param id A positive decimal number.
     * @return The id.
     * @throws InvalidArgument When it is none.
     */
    public static long id(String id) {
        if (!id.matches("[1-9][0-9]{0,17}")) {
            throw new InvalidArgument("id");
        }
        return Long.parseLong(id);
    }

    /**
     * Checks an organization's or a repository's name.
     *
     * @param parameter The contract's name of the parameter.
     * @param name The name.
     * @throws InvalidArgument When a forge would not take it.
     */
    public static void name(String parameter, String name) {
        if (!RepositoryAddress.validName(name)) {
            throw new InvalidArgument(parameter);
        }
    }

    /**
     * The repository's https address, built from the instance's web root and never taken from what
     * the forge says.
     *
     * @param webRoot The instance's web root, ending in a slash.
     * @param organization The owner.
     * @param name The name.
     * @return The address.
     */
    public static String url(String webRoot, String organization, String name) {
        return webRoot + organization + "/" + name;
    }
}
