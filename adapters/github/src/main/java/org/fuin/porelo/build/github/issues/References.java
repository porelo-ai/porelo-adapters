package org.fuin.porelo.build.github.issues;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;

/**
 * GitHub's names for what the issues service names as text: an issue's reference {@code
 * <owner>/<repository>#<number>}, a repository's https address as a scope and a project's https
 * address ({@code /orgs/<org>/projects/<n>} or {@code /users/<login>/projects/<n>}) as a board.
 */
public final class References {

    private static final String NAME = "[A-Za-z0-9](?:[A-Za-z0-9._-]{0,99})";

    /** A repository's name may start with a dot, such as {@code .github}, but is no path step. */
    private static final Pattern ISSUE =
            Pattern.compile(
                    "(" + NAME + ")/((?!\\.{1,2}#)[A-Za-z0-9._-]{1,100})#([1-9][0-9]{0,9})");

    private static final Pattern REPOSITORY = Pattern.compile("/(" + NAME + ")/(" + NAME + ")/?");

    private static final Pattern PROJECT =
            Pattern.compile("/(orgs|users)/(" + NAME + ")/projects/([1-9][0-9]{0,9})/?");

    private References() {}

    /**
     * An issue at GitHub.
     *
     * @param owner The repository's owner.
     * @param repository The repository's name.
     * @param number The issue's number.
     */
    public record Issue(String owner, String repository, long number) {

        /** {@return the reference the issues service names it by} */
        public String reference() {
            return owner + "/" + repository + "#" + number;
        }
    }

    /**
     * A repository at GitHub.
     *
     * @param owner Its owner.
     * @param name Its name.
     */
    public record Repository(String owner, String name) {}

    /**
     * A project (ProjectV2) at GitHub.
     *
     * @param owner The organization or user that owns it.
     * @param user Whether the owner is a user rather than an organization.
     * @param number The project's number.
     */
    public record Project(String owner, boolean user, int number) {}

    /**
     * Reads an issue's reference.
     *
     * @param reference {@code <owner>/<repository>#<number>}.
     * @return The issue.
     * @throws ForgeIssuesRefused NoSuchIssue when the text names no GitHub issue.
     */
    public static Issue issue(final String reference) {
        final Matcher match = ISSUE.matcher(reference);
        if (!match.matches()) {
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_ISSUE);
        }
        return new Issue(match.group(1), match.group(2), Long.parseLong(match.group(3)));
    }

    /**
     * Reads a repository's https address as a scope.
     *
     * @param scope {@code https://<host>/<owner>/<name>}.
     * @return The repository.
     * @throws ForgeIssuesRefused NoSuchScope when the text names no repository.
     */
    public static Repository repository(final String scope) {
        final Matcher match = REPOSITORY.matcher(path(scope));
        if (!match.matches()) {
            throw noSuchScope();
        }
        final String name = match.group(2);
        return new Repository(
                match.group(1),
                name.toLowerCase(Locale.ROOT).endsWith(".git")
                        ? name.substring(0, name.length() - 4)
                        : name);
    }

    /**
     * Reads a project's https address as a board.
     *
     * @param scope {@code https://<host>/orgs/<org>/projects/<n>} or {@code /users/<login>/...}.
     * @return The project.
     * @throws ForgeIssuesRefused NoSuchScope when the text names no project.
     */
    public static Project project(final String scope) {
        final Matcher match = PROJECT.matcher(path(scope));
        if (!match.matches()) {
            throw noSuchScope();
        }
        final long number = Long.parseLong(match.group(3));
        if (number > Integer.MAX_VALUE) {
            // GitHub numbers its projects in an int, so a larger number names none.
            throw noSuchScope();
        }
        return new Project(match.group(2), "users".equals(match.group(1)), (int) number);
    }

    /** Answers whether a scope names a project rather than a repository. */
    public static boolean isProject(final String scope) {
        return PROJECT.matcher(path(scope)).matches();
    }

    private static String path(final String scope) {
        try {
            final URI uri = URI.create(scope);
            if (!"https".equals(uri.getScheme())
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || uri.getRawPath() == null
                    || uri.getHost() == null
                    || uri.getHost().isBlank()) {
                throw noSuchScope();
            }
            return uri.getRawPath();
        } catch (final IllegalArgumentException e) {
            throw noSuchScope();
        }
    }

    private static ForgeIssuesRefused noSuchScope() {
        return new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
    }
}
