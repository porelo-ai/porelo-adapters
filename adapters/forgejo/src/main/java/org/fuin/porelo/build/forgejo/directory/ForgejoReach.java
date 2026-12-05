package org.fuin.porelo.build.forgejo.directory;

import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.build.api.TokenReach.Need;
import org.fuin.porelo.build.api.TokenReach.State;
import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.build.http.directory.UnknownReach;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.User;
import org.jspecify.annotations.Nullable;

/**
 * How far a Forgejo token reaches in an organization, changing nothing. Forgejo names a token's
 * permissions nowhere, so a refused read is missing and a granted one leaves a write unknown. Only
 * a refusal that names a scope is missing: any other refusal, a rate limit or a fault says nothing.
 */
final class ForgejoReach {

    private static final Pattern NAMED = Pattern.compile("scope\\(s\\): \\[([a-z:, ]{1,80})\\]");

    private ForgejoReach() {}

    /**
     * Asks how far the token reaches.
     *
     * @param client The Forgejo client of the instance.
     * @param token The token lent for the call.
     * @param org The organization.
     * @param repo A repository of it the token should reach.
     * @return One reach per need, in the order members, administration, contents, workflows.
     */
    static List<TokenReach> of(Forgejo client, String token, String org, String repo) {
        final @Nullable String login = login(client, token);
        if (login == null) {
            return UnknownReach.of(
                    "read:organization",
                    "write:organization",
                    "write:repository",
                    "write:repository");
        }
        // The read a founding makes to learn who owns the organization.
        final Answer owner = read(() -> client.organizationPermissions(token, login, org), true);
        // Making a repository in the organization takes its write; reading it shows only the read.
        final Answer organization = read(() -> client.organization(token, org), false);
        final Answer repository = read(() -> client.repository(token, org, repo), false);
        return List.of(
                new TokenReach(
                        Need.MEMBERS,
                        scopeNamed(owner.failure(), "read:organization"),
                        owner.state()),
                new TokenReach(Need.ADMINISTRATION, "write:organization", organization.state()),
                new TokenReach(Need.CONTENTS, "write:repository", repository.state()),
                new TokenReach(Need.WORKFLOWS, "write:repository", repository.state()));
    }

    private static @Nullable String login(Forgejo client, String token) {
        try {
            final User user = client.user(token);
            final String login = user.login();
            return login != null
                            && login.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,99}")
                            && !login.contains("..")
                    ? login
                    : null;
        } catch (ForgejoException ex) {
            // A 401 says the token itself is refused; any other failure says nothing of its reach.
            if (ex.kind() == FailureKind.CREDENTIAL_REFUSED && ex.status() == 401) {
                throw new DirectoryFailure(
                        Kind.CREDENTIAL_REFUSED, "Forgejo refused the lent token");
            }
            return null;
        }
    }

    /** What a read said: the state it gives, and the refusal when there was one. */
    private record Answer(State state, @Nullable ForgejoException failure) {}

    /**
     * What a read says of a permission: refused for want of it is missing; granted is the need met
     * when reading is all it asks, and otherwise leaves the writing unknown.
     */
    private static Answer read(Supplier<?> asked, boolean readIsAll) {
        try {
            asked.get();
            return new Answer(readIsAll ? State.READY : State.UNKNOWN, null);
        } catch (ForgejoException ex) {
            return new Answer(ForgejoFailures.lacksScope(ex) ? State.MISSING : State.UNKNOWN, ex);
        }
    }

    /** The scope a Forgejo refusal names, as {@code required scope(s): [read:user]} says it. */
    private static String scopeNamed(@Nullable ForgejoException refusal, String otherwise) {
        if (refusal == null || !ForgejoFailures.lacksScope(refusal)) {
            return otherwise;
        }
        final @Nullable String said =
                refusal.forgeMessage() != null ? refusal.forgeMessage() : refusal.getMessage();
        if (said == null) {
            return otherwise;
        }
        final Matcher named = NAMED.matcher(said);
        return named.find() ? named.group(1).strip() : otherwise;
    }
}
