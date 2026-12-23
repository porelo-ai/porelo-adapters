package org.fuin.porelo.build.http;

import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * A repository's owner and name, taken from its web or ssh address, and the one rule for a name a
 * forge takes. The address must lie on the instance: a web address under its web root, an ssh
 * address on its web host, or for github.com on its documented ssh.github.com (the ssh port is not
 * compared), so a token is never meant for a repository of another host.
 *
 * @param owner The owner.
 * @param name The name, without {@code .git}.
 */
public record RepositoryAddress(String owner, String name) {

    private static final String PART = "[A-Za-z0-9][A-Za-z0-9._-]{0,99}";

    private static final Pattern PATH =
            Pattern.compile("(" + PART + ")/(" + PART + "?)(?:\\.git)?/?");

    private static final Pattern SSH =
            Pattern.compile(
                    "(?:git@([^:/\\s]+):|ssh://git@([^/\\s:]+)(?::[0-9]{1,5})?/)(" + PART + "/.*)");

    /**
     * Reads an address.
     *
     * @param address The repository's https or ssh address, or its http address on an instance
     *     whose web root is http.
     * @param webRoot The instance's web root, {@code https://host[:port][/prefix]/}, or the same
     *     over http where the caller takes such an instance, on the loopback interface alone.
     * @return Owner and name.
     * @throws IllegalArgumentException When the address is none of these or lies on another host;
     *     the message names no part of it.
     */
    public static RepositoryAddress parse(String address, String webRoot) {
        final String rest;
        if (address.regionMatches(true, 0, "https://", 0, 8)
                || webRoot.startsWith("http://")
                        && address.regionMatches(true, 0, "http://", 0, 7)) {
            if (!address.regionMatches(true, 0, webRoot, 0, webRoot.length())) {
                throw new IllegalArgumentException("not an address on this instance");
            }
            rest = address.substring(webRoot.length());
        } else {
            final Matcher ssh = SSH.matcher(address);
            if (!ssh.matches()) {
                throw new IllegalArgumentException("neither an https nor an ssh address");
            }
            final String host = ssh.group(1) != null ? ssh.group(1) : ssh.group(2);
            if (!sshHostOf(URI.create(webRoot).getHost(), host)) {
                throw new IllegalArgumentException("not an address on this instance");
            }
            rest = ssh.group(3);
        }
        final Matcher path = PATH.matcher(rest);
        if (!path.matches() || !validName(path.group(1)) || !validName(path.group(2))) {
            throw new IllegalArgumentException("no owner and repository name");
        }
        return new RepositoryAddress(path.group(1), path.group(2));
    }

    /** The ssh host of an instance: its web host, and for github.com also ssh.github.com. */
    private static boolean sshHostOf(@Nullable String web, String ssh) {
        return web != null
                && (ssh.equalsIgnoreCase(web)
                        || "github.com".equalsIgnoreCase(web)
                                && "ssh.github.com".equalsIgnoreCase(ssh));
    }

    /**
     * Checks an owner, organization, login or repository name the way a forge takes it in a path.
     *
     * @param name The name.
     * @return Whether a forge takes it.
     */
    public static boolean validName(String name) {
        return name.matches(PART) && !name.endsWith(".git");
    }
}
