package org.fuin.porelo.build.github;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.forge.github.GitHubException;
import org.jspecify.annotations.Nullable;

/**
 * What every read of a build at GitHub shares: the repository an upstream names, the refusal a
 * client's failure becomes, and how GitHub's ids and states are read.
 */
final class GitHubBuildCalls {

    /**
     * {@code git@host:owner/name(.git)}, {@code ssh://git@host/owner/name(.git)}, {@code
     * https://host/owner/name(.git)}.
     */
    private static final Pattern UPSTREAM =
            Pattern.compile(
                    "^(?:[a-z+]+://)?(?:[^@/]+@)?[^:/]+[:/](?:\\d+/)?([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?$");

    private GitHubBuildCalls() {}

    /**
     * Refuses as GitHub refused - a rate limit, a credential it does not take, a repository it does
     * not show, no answer - judged by the kind of failure the client names alone. The detail names
     * the repository and, behind the adapter's words, GitHub's answer as the client cleaned it.
     *
     * @param failure What the client threw.
     * @param repository The repository asked about.
     * @return The refusal.
     */
    static BuildRefused refused(final GitHubException failure, final Repository repository) {
        final BuildRefused named = named(failure, repository);
        return new BuildRefused(
                named.reason(),
                GitHubWords.beside(String.valueOf(named.getMessage()), failure),
                named.retryAfterSeconds());
    }

    private static BuildRefused named(final GitHubException failure, final Repository repository) {
        return switch (failure.kind()) {
            case CREDENTIAL_REFUSED ->
                    new BuildRefused(
                            BuildRefused.Reason.CREDENTIAL_REFUSED,
                            "GitHub does not take this credential for "
                                    + repository
                                    + ": it is expired, revoked or wrong, or lacks Actions: Read"
                                    + " and Contents: Read");
            case NOT_FOUND ->
                    new BuildRefused(
                            BuildRefused.Reason.NO_SUCH_REPOSITORY,
                            "GitHub shows no repository " + repository + " to this credential");
            case RATE_LIMITED ->
                    new BuildRefused(
                            BuildRefused.Reason.RATE_LIMITED,
                            "GitHub's rate limit for this credential is used up",
                            seconds(failure.delay()));
            case MALFORMED, ATTACHMENT_NOT_SHOWN ->
                    new BuildRefused(
                            BuildRefused.Reason.UNREACHABLE,
                            "GitHub answered " + repository + " with something that is no answer");
            case REFUSED ->
                    new BuildRefused(
                            BuildRefused.Reason.UNREACHABLE,
                            "GitHub refused what was asked of " + repository);
            case UNAVAILABLE, WRITE_OUTCOME_UNKNOWN ->
                    new BuildRefused(BuildRefused.Reason.UNREACHABLE, "GitHub did not answer");
        };
    }

    /** How long to wait, in whole seconds rounded up; a minute when GitHub said nothing. */
    private static long seconds(final @Nullable Duration delay) {
        if (delay == null) {
            return 60;
        }
        return Math.max(1, (delay.toMillis() + 999) / 1000);
    }

    /**
     * Returns the repository an upstream address names.
     *
     * @param target What Porelo asked about.
     * @return Its owner and name.
     */
    static Repository repository(final Target target) {
        final Matcher matcher = UPSTREAM.matcher(target.upstream().strip());
        // "." and ".." would take the API path, and the token with it, outside the repository.
        if (!matcher.matches()
                || List.of(".", "..").contains(matcher.group(1))
                || List.of(".", "..").contains(matcher.group(2))) {
            // The upstream is not repeated: an address may carry credentials.
            throw new IllegalArgumentException(
                    "The upstream names no GitHub repository as owner/name");
        }
        return new Repository(matcher.group(1), matcher.group(2));
    }

    /**
     * A repository on GitHub.
     *
     * @param owner Its owner.
     * @param name Its name.
     */
    record Repository(String owner, String name) {

        /** Returns the repository's owner and name as the forge spells them. */
        @Override
        public String toString() {
            return owner + "/" + name;
        }
    }

    /** A positive id in decimal, or {@code null} for anything else. */
    static @Nullable String positive(final @Nullable Long value) {
        return value != null && value > 0 ? Long.toString(value) : null;
    }

    /** A status or a conclusion, compared in lower case. */
    static String lower(final @Nullable String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT);
    }
}
