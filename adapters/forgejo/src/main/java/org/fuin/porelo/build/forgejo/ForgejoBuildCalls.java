package org.fuin.porelo.build.forgejo;

import java.time.Duration;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.BuildRefused;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.jspecify.annotations.Nullable;

/**
 * What every read of a build at Forgejo shares: the repository an upstream names, the refusal a
 * client's failure becomes, and the text a field must hold.
 */
final class ForgejoBuildCalls {

    private static final Pattern UPSTREAM =
            Pattern.compile(
                    "^(?:[a-z+]+://)?(?:[^@/]+@)?[^:/]+[:/](?:\\d+/)?([A-Za-z0-9._-]+)/([A-Za-z0-9._-]+?)(?:\\.git)?/?$");

    private ForgejoBuildCalls() {}

    /**
     * A failure as the build contract names it, judged by its kind alone; its words are this
     * adapter's, with Forgejo's answer behind them as the client cleaned it.
     */
    static BuildRefused refused(final ForgejoException ex) {
        final BuildRefused named = named(ex);
        return new BuildRefused(
                named.reason(),
                ForgejoWords.beside(String.valueOf(named.getMessage()), ex),
                named.retryAfterSeconds());
    }

    private static BuildRefused named(final ForgejoException ex) {
        return switch (ex.kind()) {
            case CREDENTIAL_REFUSED ->
                    new BuildRefused(
                            BuildRefused.Reason.CREDENTIAL_REFUSED,
                            "Forgejo refused this credential");
            case NOT_FOUND ->
                    new BuildRefused(
                            BuildRefused.Reason.NO_SUCH_REPOSITORY,
                            "Forgejo shows no repository at this address");
            case RATE_LIMITED ->
                    new BuildRefused(
                            BuildRefused.Reason.RATE_LIMITED,
                            "Forgejo asks to slow down",
                            seconds(ex.delay()));
            case MALFORMED -> unreachable("Forgejo answered something this adapter cannot read");
            case REFUSED -> unreachable("Forgejo refused the request");
            case WRITE_OUTCOME_UNKNOWN, UNAVAILABLE -> unreachable("Forgejo did not answer");
        };
    }

    /** A wait in whole seconds, rounded up; a rate limit that names none waits a minute. */
    private static long seconds(final @Nullable Duration delay) {
        if (delay == null) return 60;
        return Math.max(0, (delay.toMillis() + 999) / 1000);
    }

    /** The text a field holds; a field Forgejo left empty where one is required ends the call. */
    static String text(final @Nullable String value) {
        if (value != null) return value;
        throw unreachable("Forgejo returned no text where one was required");
    }

    /** A refusal that Forgejo could not be read, in this adapter's words. */
    static BuildRefused unreachable(final String detail) {
        return new BuildRefused(BuildRefused.Reason.UNREACHABLE, detail);
    }

    /** Returns the repository an upstream address names, refusing any other address. */
    static Repository repository(final Target target) {
        final Matcher matcher = UPSTREAM.matcher(target.upstream().strip());
        if (!matcher.matches()
                || List.of(".", "..").contains(matcher.group(1))
                || List.of(".", "..").contains(matcher.group(2))) {
            throw new IllegalArgumentException(
                    "The upstream names no Forgejo repository as owner/name");
        }
        return new Repository(matcher.group(1), matcher.group(2));
    }

    /** A repository on Forgejo, by its owner and name. */
    record Repository(String owner, String name) {
        /** Returns the repository's owner and name as the forge spells them. */
        @Override
        public String toString() {
            return owner + "/" + name;
        }
    }
}
