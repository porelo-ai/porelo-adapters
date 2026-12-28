package org.fuin.porelo.build.forgejo.directory;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.DirectoryReader.KeyKind;
import org.fuin.porelo.build.api.DirectoryReader.Role;
import org.fuin.porelo.build.api.PersonProfile;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.ReachableRepository;
import org.fuin.porelo.build.api.Repository;
import org.fuin.porelo.build.api.RepositoryPage;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.build.forgejo.review.ForgejoInstance;
import org.fuin.porelo.build.forgejo.review.ForgejoReviewReader;
import org.fuin.porelo.build.http.RepositoryAddress;
import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.build.http.directory.ForgeDirectory;
import org.fuin.porelo.build.http.directory.Names;
import org.fuin.porelo.build.http.directory.ReachedPages;
import org.fuin.porelo.build.http.directory.SshKeys;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.Page;
import org.fuin.porelo.forge.forgejo.model.Commit;
import org.fuin.porelo.forge.forgejo.model.OrganizationPermissions;
import org.fuin.porelo.forge.forgejo.model.Permission;
import org.fuin.porelo.forge.forgejo.model.PublicKey;
import org.fuin.porelo.forge.forgejo.model.User;
import org.jspecify.annotations.Nullable;

/**
 * What Forgejo says of the accounts, keys, organizations and repositories of one instance, for
 * Porelo's directory service. Every call names the instance by its web address and carries the
 * token lent for it, keeps neither, reads only and changes nothing. Each call ends within its own
 * length, however many requests it takes, and a refusal names the service's error and never a word
 * of Forgejo's.
 */
public final class ForgejoDirectory implements ForgeDirectory {

    /**
     * A list of keys is read this many to a page, Forgejo's default maximum, and this many pages: a
     * person holds fewer.
     */
    private static final int PAGE = 50;

    private static final int LAST_PAGE = 40;

    /**
     * Repositories are listed this many to a page, Forgejo's default maximum: a page it cuts below
     * the size asked could be taken for the last.
     */
    private static final int REPOSITORIES = 50;

    private static final Pattern CURSOR = Pattern.compile("[1-9][0-9]{0,5}");

    /** The last page a cursor names; no cursor beyond it is ever given. */
    private static final int LAST_REPOSITORY_PAGE = 999_999;

    private final Function<String, Forgejo> instances;

    private final Duration callLength;

    private final Clock clock;

    /**
     * Constructor.
     *
     * @param instances Gives the Forgejo client of an instance by its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    public ForgejoDirectory(Function<String, Forgejo> instances, Duration call, Clock clock) {
        this.instances = instances;
        this.callLength = call;
        this.clock = clock;
    }

    /** The client for one call to the instance an address names; anything else asks nothing. */
    private Forgejo client(String api) {
        return instances.apply(webRoot(api)).within(clock.instant().plus(callLength));
    }

    private static String webRoot(String api) {
        try {
            return ForgejoInstance.webRoot(api);
        } catch (ForgejoReviewReader.InvalidArgument ex) {
            throw new DirectoryFailure(Kind.FAILED, "api: the instance's web address");
        }
    }

    /**
     * Reads a person's profile; Forgejo shows it to a token alone.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call, or {@code null}.
     * @param login The login.
     * @return The profile; a field Forgejo does not show is absent.
     * @throws DirectoryFailure CredentialRefused, before any request, when there is no token;
     *     NoSuchAccount when Forgejo knows no such login.
     */
    @Override
    public PersonProfile profile(String api, @Nullable String token, String login) {
        Names.name(login, "login");
        if (token == null) {
            throw new DirectoryFailure(
                    Kind.CREDENTIAL_REFUSED, "Forgejo shows a profile to a token");
        }
        final Forgejo client = client(api);
        final User user = reading(() -> client.profile(token, login), Kind.NO_SUCH_ACCOUNT);
        final String shownLogin = user.login();
        if (shownLogin == null || shownLogin.isBlank()) {
            throw new DirectoryFailure(Kind.FAILED, "Forgejo answered a profile with no login");
        }
        return new PersonProfile(shownLogin, shown(user.fullName()), shown(user.email()));
    }

    private static @Nullable String shown(@Nullable String field) {
        return field == null || field.isBlank() ? null : field;
    }

    /**
     * Lists a person's public Ed25519 keys: with a token by Forgejo's API, without one by its
     * token-less key page.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call, or {@code null}.
     * @param login The login.
     * @param kind Which keys; Forgejo lists no signing keys.
     * @return Each as {@code ssh-ed25519 <base64>}, in Forgejo's order.
     * @throws DirectoryFailure NotSupported("keys:signing") for signing keys, before any request;
     *     NoSuchAccount when Forgejo knows no such login.
     */
    @Override
    public List<String> keys(String api, @Nullable String token, String login, KeyKind kind) {
        if (kind == KeyKind.SIGNING) {
            throw new DirectoryFailure(Kind.NOT_SUPPORTED, "keys:signing");
        }
        Names.name(login, "login");
        final Forgejo client = client(api);
        if (token == null) {
            return SshKeys.ed25519(reading(() -> client.plainKeys(login), Kind.NO_SUCH_ACCOUNT));
        }
        final List<String> listed = new ArrayList<>();
        for (int number = 1; number <= LAST_PAGE; number++) {
            final int at = number;
            final Page<PublicKey> read =
                    reading(() -> client.userKeys(token, login, at, PAGE), Kind.NO_SUCH_ACCOUNT);
            read.items().forEach(key -> listed.add(key.key()));
            if (!read.more()) {
                return SshKeys.ed25519(listed);
            }
        }
        throw new DirectoryFailure(Kind.FAILED, "Forgejo lists more keys than are read");
    }

    /**
     * Tells how a person stands in an organization.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The organization.
     * @param login The person, or {@code null} for the account the token stands for.
     * @return The role: owner for an owner, member for anyone else the organization lets read.
     * @throws DirectoryFailure NoSuchOrganization when Forgejo answers 404, for an organization it
     *     does not know or one the token may not see; Failed when the token lacks the scope.
     */
    @Override
    public Role membership(String api, String token, String organization, @Nullable String login) {
        final String org = Names.name(organization, "organization");
        if (login != null) {
            Names.name(login, "login");
        }
        final Forgejo client = client(api);
        final String person =
                login != null
                        ? login
                        : Names.name(
                                nonNull(reading(() -> client.user(token), Kind.FAILED).login()),
                                "login");
        final OrganizationPermissions permissions;
        try {
            permissions = client.organizationPermissions(token, person, org);
        } catch (ForgejoException ex) {
            // A 404 is an unknown organization or one the token may not see; a 403 is a token that
            // lacks the scope, which says nothing of the person.
            if (ex.kind() != FailureKind.NOT_FOUND && ForgejoFailures.lacksScope(ex)) {
                throw ForgejoFailures.named(
                        Kind.FAILED, "the token cannot see the organization's members", ex);
            }
            throw ForgejoFailures.of(ex, Kind.NO_SUCH_ORGANIZATION);
        }
        if (Boolean.TRUE.equals(permissions.isOwner())) {
            return Role.OWNER;
        }
        if (permissions.isOwner() == null && permissions.canRead() == null) {
            throw new DirectoryFailure(Kind.FAILED, "Forgejo answered no permissions");
        }
        return Boolean.TRUE.equals(permissions.canRead())
                        || Boolean.TRUE.equals(permissions.canWrite())
                        || Boolean.TRUE.equals(permissions.isAdmin())
                ? Role.MEMBER
                : Role.NONE;
    }

    private static String nonNull(@Nullable String login) {
        if (login == null) {
            throw new DirectoryFailure(Kind.FAILED, "Forgejo answered an account with no login");
        }
        return login;
    }

    /**
     * Tells how far the token reaches for what a move asks of it, changing nothing.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The organization.
     * @param repository A repository of it the token should reach.
     * @return One reach per need, in the order members, administration, contents, workflows.
     */
    @Override
    public List<TokenReach> reach(
            String api, String token, String organization, String repository) {
        final String org = Names.name(organization, "organization");
        final String repo = Names.name(repository, "repository");
        return ForgejoReach.of(client(api), token, org, repo);
    }

    /**
     * Lists one page of an organization's repositories.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The organization.
     * @param cursor Where to start, or {@code null} for the first page.
     * @return The page and the cursor of the next, {@code null} after the last.
     * @throws DirectoryFailure NoSuchOrganization when Forgejo names none or the token may not see
     *     it.
     */
    @Override
    public RepositoryPage repositories(
            String api, String token, String organization, @Nullable String cursor) {
        final String org = Names.name(organization, "organization");
        if (cursor != null && !CURSOR.matcher(cursor).matches()) {
            throw new DirectoryFailure(Kind.FAILED, "cursor: none this adapter gave");
        }
        final int number = cursor == null ? 1 : Integer.parseInt(cursor);
        final Forgejo client = client(api);
        final Page<org.fuin.porelo.forge.forgejo.model.Repository> read =
                reading(
                        () -> client.orgRepositories(token, org, number, REPOSITORIES),
                        Kind.NO_SUCH_ORGANIZATION);
        final List<Repository> repositories = new ArrayList<>();
        for (var each : read.items()) {
            final String name = each.name();
            if (name == null || name.isBlank()) {
                throw new DirectoryFailure(Kind.FAILED, "Forgejo listed a repository with no name");
            }
            repositories.add(new Repository(name, mirrorOf(each)));
        }
        final boolean next = read.more() && number < LAST_REPOSITORY_PAGE;
        return new RepositoryPage(repositories, next ? Integer.toString(number + 1) : null);
    }

    /**
     * The address a mirror was made from, without any credentials in it; none for a repository that
     * is no mirror, or one whose original address is no absolute http or https address.
     */
    private static @Nullable String mirrorOf(org.fuin.porelo.forge.forgejo.model.Repository each) {
        final String original = shown(each.originalUrl());
        if (original == null || !Boolean.TRUE.equals(each.mirror())) {
            return null;
        }
        try {
            final URI address = new URI(original);
            final String scheme = address.getScheme();
            if (address.getHost() == null
                    || scheme == null
                    || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
                return null;
            }
            return scheme.toLowerCase(Locale.ROOT)
                    + "://"
                    + address.getRawAuthority()
                            .substring(address.getRawAuthority().indexOf('@') + 1)
                    + address.getRawPath()
                    + (address.getRawQuery() == null ? "" : "?" + address.getRawQuery());
        } catch (URISyntaxException ex) {
            return null;
        }
    }

    /**
     * Lists one page of the repositories the token reaches: its account's own, those it
     * collaborates on and those of its organizations.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param search What a repository's full name holds, case ignored, or {@code null}.
     * @param cursor Where to start, or {@code null} for the first page.
     * @return The page and the cursor of the next, {@code null} after the last.
     * @throws DirectoryFailure CredentialRefused when Forgejo refuses the token; Failed for a
     *     cursor this adapter did not give, before any request.
     */
    @Override
    public ReachablePage reachable(
            String api, String token, @Nullable String search, @Nullable String cursor) {
        final int number = ReachedPages.number(cursor);
        final Forgejo client = client(api);
        final Page<org.fuin.porelo.forge.forgejo.model.Repository> read =
                reading(() -> client.userRepositories(token, number, REPOSITORIES), Kind.FAILED);
        return ReachedPages.answer(
                number,
                read.more(),
                read.items().stream().map(ForgejoDirectory::reached).toList(),
                search);
    }

    private static ReachableRepository reached(
            org.fuin.porelo.forge.forgejo.model.Repository each) {
        final String fullName = shown(each.fullName());
        final String https = shown(each.cloneUrl());
        final Boolean hidden = each._private();
        if (fullName == null || https == null || hidden == null) {
            throw new DirectoryFailure(
                    Kind.FAILED,
                    "Forgejo listed a repository with no name, no address or no visibility");
        }
        final Permission permissions = each.permissions();
        return new ReachableRepository(
                fullName,
                https,
                shown(each.sshUrl()),
                Boolean.TRUE.equals(each.empty()) ? null : shown(each.defaultBranch()),
                hidden,
                permissions == null ? null : permissions.push());
    }

    /**
     * Forgejo has no installations.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @return Never.
     * @throws DirectoryFailure NotSupported("installation"), before any request.
     */
    @Override
    public boolean installation(String api, String token) {
        throw new DirectoryFailure(Kind.NOT_SUPPORTED, "installation");
    }

    /**
     * Reads the newest commit of a repository's default branch.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param repository The repository's https or ssh address.
     * @return The full commit id; {@code null} for an empty repository.
     * @throws DirectoryFailure NoSuchRepository when Forgejo names none or the token may not see
     *     it.
     */
    @Override
    public @Nullable String revision(String api, String token, String repository) {
        final RepositoryAddress at = Names.repository(repository, webRoot(api));
        final Forgejo client = client(api);
        final Page<Commit> commits;
        try {
            commits = client.commits(token, at.owner(), at.name(), 1, 1);
        } catch (ForgejoException ex) {
            // Forgejo answers an empty repository's commits with a 409.
            if (ex.kind() == FailureKind.REFUSED && ex.status() == 409) {
                return null;
            }
            throw ForgejoFailures.of(ex, Kind.NO_SUCH_REPOSITORY);
        }
        if (commits.items().isEmpty()) {
            return null;
        }
        final String sha = commits.items().getFirst().sha();
        if (sha == null || !Names.commit(sha)) {
            throw new DirectoryFailure(Kind.FAILED, "Forgejo named no commit id");
        }
        return sha;
    }

    private static <T> T reading(Supplier<T> asked, Kind missing) {
        try {
            return asked.get();
        } catch (ForgejoException ex) {
            throw ForgejoFailures.of(ex, missing);
        }
    }
}
