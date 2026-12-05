package org.fuin.porelo.build.http.admin;

/** A public key's material: its type and base64, which a forge keeps whatever the comment is. */
public final class KeyMaterial {

    /** The most characters a key's comment holds. */
    static final int COMMENT = 256;

    private KeyMaterial() {}

    /**
     * Whether a text is a public key line: a type and base64 on one line, then maybe a comment of
     * bounded length. No control character, line or paragraph separator is allowed anywhere.
     *
     * @param key The text.
     * @return Whether it is.
     */
    public static boolean valid(String key) {
        if (key.chars().anyMatch(c -> Character.isISOControl(c) || c == 0x2028 || c == 0x2029)) {
            return false;
        }
        final String[] parts = key.strip().split("\\s+", 3);
        return parts.length >= 2
                && parts[0].matches("[A-Za-z0-9@._-]{1,64}")
                && parts[1].matches("[A-Za-z0-9+/]{16,8192}={0,3}")
                && (parts.length == 2 || parts[2].length() <= COMMENT);
    }

    /**
     * Whether two key lines hold the same key, ignoring their comments and white space.
     *
     * @param held One line.
     * @param key The other.
     * @return Whether type and base64 are equal.
     */
    public static boolean same(String held, String key) {
        final String[] one = held.strip().split("\\s+");
        final String[] other = key.strip().split("\\s+");
        return one.length >= 2
                && other.length >= 2
                && one[0].equals(other[0])
                && one[1].equals(other[1]);
    }
}
