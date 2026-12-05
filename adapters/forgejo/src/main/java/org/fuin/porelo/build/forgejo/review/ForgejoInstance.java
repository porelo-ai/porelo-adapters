package org.fuin.porelo.build.forgejo.review;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Locale;

/**
 * A Forgejo instance as Porelo names it in each review call: its web root, {@code
 * https://<host>[:port][/<prefix>]/}, or the same over http on the loopback interface, from which
 * its REST base is derived. An address that is none is refused before any request, so a token never
 * reaches a host other than its instance's.
 */
final class ForgejoInstance {

    private ForgejoInstance() {}

    /**
     * The REST base of an instance, its web root followed by {@code api/v1/}.
     *
     * @param instance The instance's web root.
     * @return Its REST base.
     * @throws ForgejoReviewReader.InvalidArgument When the address is no instance's web root.
     */
    static String restBase(String instance) {
        return webRoot(instance) + "api/v1/";
    }

    /** The instance's web root, built from its parsed parts, never from the text given. */
    static String webRoot(String instance) {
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

    /** Whether a host is the loopback interface, where a host's own Forgejo answers. */
    private static boolean loopback(String host) {
        return List.of("127.0.0.1", "[::1]", "localhost").contains(host);
    }
}
