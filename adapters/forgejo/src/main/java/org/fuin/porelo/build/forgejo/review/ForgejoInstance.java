package org.fuin.porelo.build.forgejo.review;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;

/**
 * A Forgejo instance as Porelo names it in each review call: its web root, {@code
 * https://<host>[:port][/<prefix>]/}, or the same over http on the loopback interface. An address
 * that is none is refused before any client is made, so a token never reaches a host other than its
 * instance's, nor one in the clear.
 */
public final class ForgejoInstance {

    /**
     * The hosts of the loopback interface, where a host's own Forgejo answers over http, in lower
     * case and an IPv6 address in brackets.
     */
    public static final List<String> LOOPBACK = List.of("127.0.0.1", "[::1]", "localhost");

    private ForgejoInstance() {}

    /**
     * The instance's web root, built from its parsed parts, never from the text given.
     *
     * @param instance The address Porelo names.
     * @return The web root.
     * @throws ForgejoReviewReader.InvalidArgument When the address is no instance's web root.
     */
    public static String webRoot(String instance) {
        final URI given;
        try {
            given = new URI(instance.endsWith("/") ? instance : instance + "/");
        } catch (URISyntaxException ex) {
            throw new ForgejoReviewReader.InvalidArgument("api");
        }
        final String scheme = given.getScheme() == null ? "" : given.getScheme();
        final String host = given.getHost() == null ? "" : given.getHost().toLowerCase(Locale.ROOT);
        final String port = given.getPort() == -1 ? "" : ":" + given.getPort();
        final String path = given.getRawPath() == null ? "" : given.getRawPath();
        if (!("https".equals(scheme) || "http".equals(scheme) && loopback(host))
                || host.isEmpty()
                || host.endsWith(".")
                || given.getPort() == 0
                || given.getPort() > 65535
                || !(host + port).equalsIgnoreCase(String.valueOf(given.getRawAuthority()))
                || given.getRawQuery() != null
                || given.getRawFragment() != null
                || !path.startsWith("/")
                || path.contains("//")
                || path.contains("/./")
                || path.contains("/../")
                || path.contains("%")
                || path.contains("\\")
                || path.endsWith("/api/v1/")) {
            throw new ForgejoReviewReader.InvalidArgument("api");
        }
        return scheme + "://" + host + port + path;
    }

    /**
     * Whether a host is the loopback interface, where a host's own Forgejo answers: the one place a
     * token may travel over http, since it never leaves the machine.
     *
     * @param host The host, in lower case, an IPv6 address in brackets.
     * @return Whether it is {@code 127.0.0.1}, {@code [::1]} or {@code localhost}.
     */
    public static boolean loopback(String host) {
        return LOOPBACK.contains(host);
    }
}
