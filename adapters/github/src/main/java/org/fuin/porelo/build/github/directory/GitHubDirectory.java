package org.fuin.porelo.build.github.directory;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.DirectoryReader.KeyKind;
import org.fuin.porelo.build.api.DirectoryReader.Role;
import org.fuin.porelo.build.api.PersonProfile;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.ReachableRepository;
import org.fuin.porelo.build.api.RepositoryPage;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.build.github.review.GitHubInstance;
import org.fuin.porelo.build.github.review.GitHubReview;
import org.fuin.porelo.build.http.RepositoryAddress;
import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.build.http.directory.ForgeDirectory;
import org.fuin.porelo.build.http.directory.Names;
import org.fuin.porelo.build.http.directory.ReachedPages;
import org.fuin.porelo.build.http.directory.SshKeys;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Commit;
import org.fuin.porelo.forge.github.model.PrivateUser;
import org.fuin.porelo.forge.github.model.PublicUser;
import org.fuin.porelo.forge.github.model.Repository;
import org.fuin.porelo.forge.github.model.RepositoryPermissions;
import org.fuin.porelo.forge.github.model.SshSigningKey;
import org.fuin.porelo.forge.github.model.UsersGetAuthenticated200Response;
import org.jspecify.annotations.Nullable;

/**
 * What GitHub says of the accounts, keys, organizations and repositories of one instance, for
 * Porelo's directory service. Every call names the instance by its web address and carries the
 * token lent for it, keeps neither, reads only and changes nothing. Each call ends within its own
 * length, however many requests it takes, and a refusal names the service's error and never a word
 * of GitHub's.
 */
public final class GitHubDirectory implements ForgeDirectory {

    /**
     * A host key as {@code <type> <base64>}: no line of another form reaches a known-hosts file.
     */
    private static final Pattern HOST_KEY =
            Pattern.compile("[a-z0-9][a-z0-9@.-]{0,63} [A-Za-z0-9+/]{1,2048}={0,2}");

    /** A list of keys is read this many to a page, and this many pages: a person holds fewer. */
    private static final int PAGE = 100;

    private static final int LAST_PAGE = 20;

    /** Repositories are listed this many to a page, the most GitHub gives. */
    private static final int REPOSITORIES = 100;

    private final Function<String, GitHub> rest;

    private final Duration callLength;

    private final Clock clock;

    /**
     * Constructor.
     *
     * @param rest Makes the REST client of an instance from its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    public GitHubDirectory(Function<String, GitHub> rest, Duration call, Clock clock) {
        this.rest = rest;
        this.callLength = call;
        this.clock = clock;
    }

    /** The client for one call to the instance an address names; anything else asks nothing. */
    private GitHub client(String api) {
        final String root = webRoot(api);
        return rest.apply(root).within(clock.instant().plus(callLength));
    }

    private static String webRoot(String api) {
        try {
            return GitHubInstance.webRoot(api);
        } catch (GitHubReview.InvalidArgument ex) {
            throw new DirectoryFailure(Kind.FAILED, "api: the instance's web address");
        }
    }

    /**
     * Reads a person's public profile; GitHub's API shows it without a token.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call, or {@code null}; the client asks without it.
     * @param login The login.
     * @return The profile; a field GitHub does not show is absent.
     * @throws DirectoryFailure NoSuchAccount when GitHub knows no such login.
     */
    @Override
    public PersonProfile profile(String api, @Nullable String token, String login) {
        Names.name(login, "login");
        final GitHub client = client(api);
        final UsersGetAuthenticated200Response user =
                reading(() -> client.profile(login), Kind.NO_SUCH_ACCOUNT);
        return switch (user) {
            case PublicUser person -> shownProfile(person.login(), person.name(), person.email());
            case PrivateUser person -> shownProfile(person.login(), person.name(), person.email());
            default -> throw new DirectoryFailure(Kind.FAILED, "GitHub answered no profile");
        };
    }

    private static PersonProfile shownProfile(
            @Nullable String login, @Nullable String name, @Nullable String email) {
        if (login == null || login.isBlank()) {
            throw new DirectoryFailure(Kind.FAILED, "GitHub answered a profile with no login");
        }
        return new PersonProfile(login, shown(name), shown(email));
    }

    private static @Nullable String shown(@Nullable String field) {
        return field == null || field.isBlank() ? null : field;
    }

    /**
     * Lists a person's public Ed25519 keys of one kind; the key page of its web host lists them
     * without a token.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call, or {@code null}; the client asks without it.
     * @param login The login.
     * @param kind Which keys.
     * @return Each as {@code ssh-ed25519 <base64>}, in GitHub's order.
     * @throws DirectoryFailure NoSuchAccount when GitHub knows no such login.
     */
    @Override
    public List<String> keys(String api, @Nullable String token, String login, KeyKind kind) {
        Names.name(login, "login");
        final GitHub client = client(api);
        if (kind == KeyKind.AUTHENTICATION) {
            // The key page of the web host asks no API and spends no rate limit.
            return SshKeys.ed25519(reading(() -> client.plainKeys(login), Kind.NO_SUCH_ACCOUNT));
        }
        final List<String> listed = new ArrayList<>();
        for (int number = 1; number <= LAST_PAGE; number++) {
            final int at = number;
            final Page<SshSigningKey> read =
                    reading(() -> client.signingKeys(login, at, PAGE), Kind.NO_SUCH_ACCOUNT);
            read.items().forEach(key -> listed.add(key.key()));
            if (!read.more()) {
                return SshKeys.ed25519(listed);
            }
        }
        throw new DirectoryFailure(Kind.FAILED, "GitHub lists more keys than are read");
    }

    /**
     * Lists the SSH host keys GitHub publishes in its meta answer, which takes no token.
     *
     * @param api The instance's web address.
     * @return Each as {@code <type> <base64>}, in GitHub's order; empty when the instance publishes
     *     none.
     * @throws DirectoryFailure Failed when an answered key has another form: a list cut short would
     *     read as a host that dropped a key.
     */
    @Override
    public List<String> hostKeys(String api) {
        final GitHub client = client(api);
        final List<String> keys = reading(client::meta, Kind.FAILED).sshKeys();
        if (keys == null) {
            return List.of();
        }
        for (final String key : keys) {
            if (!HOST_KEY.matcher(key).matches()) {
                throw new DirectoryFailure(
                        Kind.FAILED, "GitHub answered an SSH host key of another form");
            }
        }
        return List.copyOf(keys);
    }

    /**
     * Tells how a person stands in an organization.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The organization.
     * @param login The person, or {@code null} for the account the token stands for.
     * @return The role: owner is an active admin, member any other active member.
     * @throws DirectoryFailure Failed when the token cannot see the organization's members, which
     *     says nothing of the person.
     */
    @Override
    public Role membership(String api, String token, String organization, @Nullable String login) {
        final String org = Names.name(organization, "organization");
        if (login != null) {
            Names.name(login, "login");
        }
        return GitHubMembership.of(client(api), token, org, login);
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
        return GitHubReach.of(client(api), token, org, repo);
    }

    /**
     * Lists an organization's repositories; GitHub's client does not list them.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The organization.
     * @param cursor Where to start, or {@code null}.
     * @return Never.
     * @throws DirectoryFailure NotSupported, before any request.
     */
    @Override
    public RepositoryPage repositories(
            String api, String token, String organization, @Nullable String cursor) {
        throw new DirectoryFailure(Kind.NOT_SUPPORTED, "repositories");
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
     * @throws DirectoryFailure CredentialRefused when GitHub refuses the token; Failed for a cursor
     *     this adapter did not give, before any request.
     */
    @Override
    public ReachablePage reachable(
            String api, String token, @Nullable String search, @Nullable String cursor) {
        final int number = ReachedPages.number(cursor);
        final GitHub client = client(api);
        final Page<Repository> read =
                reading(() -> client.userRepositories(token, number, REPOSITORIES), Kind.FAILED);
        return ReachedPages.answer(
                number,
                read.more(),
                read.items().stream().map(GitHubDirectory::reached).toList(),
                search);
    }

    private static ReachableRepository reached(Repository each) {
        final String fullName = shown(each.fullName());
        final String https = shown(each.cloneUrl());
        if (fullName == null || https == null) {
            throw new DirectoryFailure(
                    Kind.FAILED, "GitHub listed a repository with no name or address");
        }
        final RepositoryPermissions permissions = each.permissions();
        return new ReachableRepository(
                fullName,
                https,
                shown(each.sshUrl()),
                shown(each.defaultBranch()),
                each._private(),
                permissions == null ? null : permissions.push());
    }

    /**
     * Tells whether an installation token sees at least one repository.
     *
     * @param api The instance's web address.
     * @param token The installation token lent for this call.
     * @return Whether it does.
     */
    @Override
    public boolean installation(String api, String token) {
        final GitHub client = client(api);
        return !reading(() -> client.installationRepositories(token, 1, 1), Kind.FAILED)
                .items()
                .isEmpty();
    }

    /**
     * Reads the newest commit of a repository's default branch.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param repository The repository's https or ssh address.
     * @return The full commit id; {@code null} for an empty repository.
     * @throws DirectoryFailure NoSuchRepository when GitHub names none or the token may not see it.
     */
    @Override
    public @Nullable String revision(String api, String token, String repository) {
        final RepositoryAddress at = Names.repository(repository, webRoot(api));
        final GitHub client = client(api);
        final List<Commit> commits;
        try {
            commits = client.commits(token, at.owner(), at.name(), 1, 1).items();
        } catch (GitHubException ex) {
            // GitHub answers an empty repository's commits with a 409.
            if (ex.kind() == FailureKind.REFUSED && ex.status() == 409) {
                return null;
            }
            throw GitHubFailures.of(ex, Kind.NO_SUCH_REPOSITORY);
        }
        if (commits.isEmpty()) {
            return null;
        }
        final String sha = commits.getFirst().sha();
        if (sha == null || !Names.commit(sha)) {
            throw new DirectoryFailure(Kind.FAILED, "GitHub named no commit id");
        }
        return sha;
    }

    private static <T> T reading(Supplier<T> asked, Kind missing) {
        try {
            return asked.get();
        } catch (GitHubException ex) {
            throw GitHubFailures.of(ex, missing);
        }
    }
}
