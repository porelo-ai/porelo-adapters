package org.fuin.porelo.build.github.review;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;

/**
 * A GitHub instance as Porelo names it in each review call: its web address, such as {@code
 * https://github.com/}, from which its REST base is derived. An address that is none is refused
 * before any request, so a token never reaches a host other than its instance's.
 */
final class GitHubInstance {

    /** github.com's web root, whose API lies on a host of its own. */
    private static final String GITHUB_COM = "https://github.com/";

    private GitHubInstance() {}

    /**
     * The REST base of an instance: {@code https://api.github.com} for github.com, {@code
     * https://<host>[:port]/api/v3} for an Enterprise Server.
     *
     * @param instance The instance's web address.
     * @return Its REST base.
     * @throws GitHubReview.InvalidArgument When the address is no instance's web address.
     */
    static String restBase(String instance) {
        final String root = webRoot(instance);
        return isGitHubCom(root) ? "https://api.github.com" : root + "api/v3";
    }

    /**
     * Whether a web root is github.com's.
     *
     * @param root A web root as {@link #webRoot} gives it.
     * @return Whether it is {@code https://github.com/}.
     */
    static boolean isGitHubCom(String root) {
        return GITHUB_COM.equals(root);
    }

    /**
     * The instance's web root, {@code https://<host>[:port]/}. An API address, {@code
     * api.github.com} or an Enterprise Server's {@code /api/v3}, is refused, as is any other host
     * of github.com's than {@code github.com} itself.
     */
    static String webRoot(String instance) {
        final URI given;
        try {
            given = new URI(instance);
        } catch (URISyntaxException ex) {
            throw new GitHubReview.InvalidArgument("api: no URL");
        }
        final String path = given.getRawPath() == null ? "" : given.getRawPath();
        final String host = given.getHost() == null ? "" : given.getHost().toLowerCase(Locale.ROOT);
        final String port = given.getPort() == -1 ? "" : ":" + given.getPort();
        if (!"https".equals(given.getScheme())
                || host.isEmpty()
                || !(host + port).equalsIgnoreCase(String.valueOf(given.getRawAuthority()))
                || given.getRawQuery() != null
                || given.getRawFragment() != null
                || !(path.isEmpty() || "/".equals(path))
                || given.getPort() == 0
                || given.getPort() > 65535
                || host.endsWith(".")
                // github.com is named as such: its API host, another of its hosts or a port would
                // send the token where github.com's web address does not lead.
                || host.endsWith(".github.com")
                || "github.com".equals(host) && !port.isEmpty()) {
            throw new GitHubReview.InvalidArgument(
                    "api: the instance's web address, https://<host>[:port]/");
        }
        return "https://" + host + port + "/";
    }
}
