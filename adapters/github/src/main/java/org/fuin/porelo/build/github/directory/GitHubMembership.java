package org.fuin.porelo.build.github.directory;

import java.util.List;
import org.fuin.porelo.build.api.DirectoryReader.Role;
import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.AppsListReposAccessibleToInstallation200ResponseRepositoriesInner;
import org.fuin.porelo.forge.github.model.OrgMembership;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.jspecify.annotations.Nullable;

/**
 * How a person stands in an organization on GitHub. A refusal of what the token may not see, or of
 * a permission it lacks, says nothing of the person, so it is no answer: only an admin of the
 * organization, or an installation of it, sees every membership.
 */
final class GitHubMembership {

    private GitHubMembership() {}

    /**
     * Asks how a person stands.
     *
     * @param client The GitHub client of the instance.
     * @param token The token lent for the call.
     * @param org The organization.
     * @param login The person, or {@code null} for the account the token stands for.
     * @return The role: owner is an active admin, member any other active member.
     * @throws DirectoryFailure NoSuchOrganization when GitHub answers 404 and nothing shows the
     *     person is no member; Failed when the token lacks the permission to see the members.
     */
    static Role of(GitHub client, String token, String org, @Nullable String login) {
        final GitHubException refusal;
        try {
            return role(
                    login == null
                            ? client.membership(token, org)
                            : client.orgMembership(token, org, login));
        } catch (GitHubException ex) {
            if (ex.kind() != FailureKind.NOT_FOUND && !lacksPermission(ex)) {
                throw GitHubFailures.of(ex, Kind.NO_SUCH_ORGANIZATION);
            }
            refusal = ex;
        }
        final boolean notFound = refusal.kind() == FailureKind.NOT_FOUND;
        // Anybody else gets a 404 for a membership they may not see, which says nothing of the
        // person; an admin of the organization or its installation sees every one.
        final Own own = login == null ? new Own(null, notFound) : ownMembership(client, token, org);
        if (own.held() != null
                        && own.held().state() == OrgMembership.StateEnum.ACTIVE
                        && own.held().role() == OrgMembership.RoleEnum.ADMIN
                || installedOn(client, token, org)) {
            return Role.NONE;
        }
        // GitHub shows the token no such organization at all: neither the person's membership nor
        // its own, and no installation of it.
        if (notFound && own.held() == null && own.notFound()) {
            throw GitHubFailures.named(
                    Kind.NO_SUCH_ORGANIZATION, "GitHub names no such organization", refusal);
        }
        throw GitHubFailures.named(
                Kind.FAILED, "the token cannot see the organization's members", refusal);
    }

    private static boolean lacksPermission(GitHubException ex) {
        return ex.singleSignOnRequired()
                || ex.kind() == FailureKind.CREDENTIAL_REFUSED && ex.status() == 403;
    }

    private static Role role(OrgMembership membership) {
        if (membership.state() == OrgMembership.StateEnum.PENDING) {
            return Role.NONE;
        }
        if (membership.state() != OrgMembership.StateEnum.ACTIVE) {
            throw new DirectoryFailure(Kind.FAILED, "GitHub answered a membership of no state");
        }
        return membership.role() == OrgMembership.RoleEnum.ADMIN ? Role.OWNER : Role.MEMBER;
    }

    /** The token's own membership, when GitHub shows it, and whether GitHub answered 404. */
    private record Own(@Nullable OrgMembership held, boolean notFound) {}

    private static Own ownMembership(GitHub client, String token, String org) {
        try {
            return new Own(client.membership(token, org), false);
        } catch (GitHubException ex) {
            if (!blind(ex)) {
                throw GitHubFailures.of(ex, Kind.NO_SUCH_ORGANIZATION);
            }
            return new Own(null, ex.kind() == FailureKind.NOT_FOUND);
        }
    }

    /**
     * Whether the token is a GitHub App's installation token for the organization: such a token has
     * no account to ask about, and the repositories its installation reaches are the
     * organization's. An installation that reaches none cannot say whose it is.
     */
    private static boolean installedOn(GitHub client, String token, String org) {
        try {
            final List<AppsListReposAccessibleToInstallation200ResponseRepositoriesInner> reached =
                    client.installationRepositories(token, 1, 1).items();
            if (reached.isEmpty()) {
                return false;
            }
            final SimpleUser owner = reached.getFirst().owner();
            return owner != null
                    && "Organization".equals(owner.type())
                    && org.equalsIgnoreCase(owner.login());
        } catch (GitHubException ex) {
            if (!blind(ex)) {
                throw GitHubFailures.of(ex, Kind.NO_SUCH_ORGANIZATION);
            }
            return false;
        }
    }

    /** A refusal of what the token may not see, as against a limit or a fault. */
    private static boolean blind(GitHubException ex) {
        return ex.singleSignOnRequired()
                || ex.kind() == FailureKind.NOT_FOUND
                || ex.kind() == FailureKind.CREDENTIAL_REFUSED
                || ex.kind() == FailureKind.REFUSED;
    }
}
