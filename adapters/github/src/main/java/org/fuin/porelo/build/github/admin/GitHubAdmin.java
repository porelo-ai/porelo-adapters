package org.fuin.porelo.build.github.admin;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.function.Function;
import java.util.function.Supplier;
import org.fuin.porelo.build.github.review.GitHubInstance;
import org.fuin.porelo.build.github.review.GitHubReview;
import org.fuin.porelo.build.http.RepositoryAddress;
import org.fuin.porelo.build.http.admin.AdminFailure;
import org.fuin.porelo.build.http.admin.Administration;
import org.fuin.porelo.build.http.admin.DeployKey;
import org.fuin.porelo.build.http.admin.DeployKeys;
import org.fuin.porelo.build.http.admin.Fault;
import org.fuin.porelo.build.http.admin.Faults;
import org.fuin.porelo.build.http.admin.ForgeAdmin;
import org.fuin.porelo.build.http.admin.InvalidArgument;
import org.fuin.porelo.build.http.admin.RepositoryMaker;
import org.fuin.porelo.forge.common.ForgeAnswer;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.ReposCreateDeployKeyRequest;
import org.fuin.porelo.forge.github.model.ReposCreateInOrgRequest;
import org.jspecify.annotations.Nullable;

/**
 * The writes Porelo makes at a GitHub instance beyond a review: a repository's deploy keys and the
 * making of a repository. Every call takes the instance's web address and the token lent for it,
 * sends each write once and answers a failure as an {@link AdminFailure}, a parameter it cannot
 * take as an {@link InvalidArgument}.
 */
public final class GitHubAdmin implements ForgeAdmin {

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
    public GitHubAdmin(Function<String, GitHub> rest, Duration call, Clock clock) {
        this.rest = rest;
        this.callLength = call;
        this.clock = clock;
    }

    /**
     * Lists a repository's deploy keys, every page.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param repository The repository's https or ssh address.
     * @return The keys.
     */
    @Override
    public List<DeployKey> deployKeys(String api, String token, String repository) {
        final String web = web(api);
        return Administration.deployKeys(backend(web, token), web, repository);
    }

    /**
     * Adds a deploy key unless the repository holds its key material already.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param repository The repository's https or ssh address.
     * @param title What GitHub lists it as.
     * @param key The public key, its type and base64.
     * @param readOnly Whether it only reads.
     * @return The key's id and whether this call added it.
     */
    @Override
    public DeployKeys.Added addDeployKey(
            String api,
            String token,
            String repository,
            String title,
            String key,
            boolean readOnly) {
        final String web = web(api);
        return Administration.addDeployKey(
                backend(web, token), web, repository, title, key, readOnly);
    }

    /**
     * Removes a deploy key by id; one already gone is done.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param repository The repository's https or ssh address.
     * @param id The key's id, a positive decimal number.
     */
    @Override
    public void removeDeployKey(String api, String token, String repository, String id) {
        final String web = web(api);
        Administration.removeDeployKey(backend(web, token), web, repository, id);
    }

    /**
     * Makes a repository in an organization, empty, or answers the one already there when it is
     * empty and of the visibility asked.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The owner.
     * @param name The repository's name, without {@code .git}.
     * @param isPrivate Whether it is private.
     * @return Its https address and whether this call made it.
     */
    @Override
    public RepositoryMaker.Made createRepository(
            String api, String token, String organization, String name, boolean isPrivate) {
        final String web = web(api);
        return Administration.createRepository(
                backend(web, token), web, organization, name, isPrivate);
    }

    /** The instance's web root; an address that is none asks nothing. */
    private static String web(String api) {
        try {
            return GitHubInstance.webRoot(api);
        } catch (GitHubReview.InvalidArgument ex) {
            throw new InvalidArgument("api");
        }
    }

    /** The requests of one call: the client's requests end within the call's length. */
    private Administration.Backend backend(String web, String token) {
        return new Backend(rest.apply(web).within(clock.instant().plus(callLength)), token);
    }

    /** What one call asks of GitHub, with each failure of the client named. */
    private record Backend(GitHub client, String token) implements Administration.Backend {

        /** GitHub's maximum of a page. */
        @Override
        public int keysPerPage() {
            return 100;
        }

        @Override
        public List<DeployKey> keys(RepositoryAddress at, int page, int perPage) {
            return calling(
                    false,
                    () ->
                            client
                                    .deployKeys(token, at.owner(), at.name(), page, perPage)
                                    .items()
                                    .stream()
                                    .map(Backend::listed)
                                    .toList());
        }

        @Override
        public DeployKey addKey(RepositoryAddress at, String title, String key, boolean readOnly) {
            try {
                return listed(
                        client.addDeployKey(
                                token,
                                at.owner(),
                                at.name(),
                                new ReposCreateDeployKeyRequest(title, key, readOnly)));
            } catch (GitHubException ex) {
                if (ex.kind() == FailureKind.REFUSED) {
                    throw Faults.keyRefused("GitHub", failed(ex), key);
                }
                throw failure(ex, true, AdminFailure.Kind.NO_SUCH_REPOSITORY);
            }
        }

        @Override
        public void removeKey(RepositoryAddress at, long id) {
            calling(
                    true,
                    () -> {
                        client.deleteDeployKey(token, at.owner(), at.name(), id);
                        return null;
                    });
        }

        @Override
        public RepositoryMaker.@Nullable Existing repository(String organization, String name) {
            try {
                final var found = client.repository(token, organization, name);
                return new RepositoryMaker.Existing(found._private(), empty(organization, name));
            } catch (GitHubException ex) {
                if (ex.kind() == FailureKind.NOT_FOUND) {
                    return null;
                }
                throw failure(ex, false, AdminFailure.Kind.NO_SUCH_REPOSITORY);
            }
        }

        @Override
        public void create(String organization, String name, boolean isPrivate) {
            try {
                // Empty: the first signed commit is Porelo's, and an auto_init commit nobody
                // signed would stand before it.
                client.createRepository(
                        token,
                        organization,
                        new ReposCreateInOrgRequest(
                                name, null, null, isPrivate, null, null, null, null, null, null,
                                null, false, null, null, null, null, null, null, null, null, null,
                                null, null, null, null));
            } catch (GitHubException ex) {
                if (ex.kind() == FailureKind.REFUSED
                        && (ex.status() == 422 || ex.status() == 409)) {
                    throw new RepositoryMaker.Taken(said(ex), ex);
                }
                throw failure(ex, true, AdminFailure.Kind.NO_SUCH_ORGANIZATION);
            }
        }

        /** Whether a repository holds no commit: GitHub answers 409 for an empty one's commits. */
        private boolean empty(String owner, String name) {
            try {
                return client.commits(token, owner, name, 1, 1).items().isEmpty();
            } catch (GitHubException ex) {
                if (ex.kind() == FailureKind.REFUSED && ex.status() == 409) {
                    return true;
                }
                throw failure(ex, false, AdminFailure.Kind.NO_SUCH_REPOSITORY);
            }
        }

        private static <T> T calling(boolean write, Supplier<T> call) {
            try {
                return call.get();
            } catch (GitHubException ex) {
                throw failure(ex, write, AdminFailure.Kind.NO_SUCH_REPOSITORY);
            }
        }

        private static DeployKey listed(org.fuin.porelo.forge.github.model.DeployKey key) {
            if (key.id() == null || key.id() <= 0 || key.key() == null) {
                throw new AdminFailure(
                        AdminFailure.Kind.FAILED, "GitHub did not name a listed key");
            }
            return new DeployKey(
                    Long.toString(key.id()),
                    key.title() == null ? "" : key.title(),
                    key.key(),
                    Boolean.TRUE.equals(key.readOnly()));
        }

        private static Fault fault(FailureKind kind) {
            return switch (kind) {
                case CREDENTIAL_REFUSED -> Fault.CREDENTIAL_REFUSED;
                case NOT_FOUND -> Fault.NOT_FOUND;
                case RATE_LIMITED -> Fault.RATE_LIMITED;
                case WRITE_OUTCOME_UNKNOWN -> Fault.WRITE_OUTCOME_UNKNOWN;
                case REFUSED -> Fault.REFUSED;
                // No call of this service asks for an attachment.
                case MALFORMED, ATTACHMENT_NOT_SHOWN -> Fault.MALFORMED;
                case UNAVAILABLE -> Fault.UNAVAILABLE;
            };
        }

        private static AdminFailure failure(
                GitHubException failure, boolean write, AdminFailure.Kind missing) {
            return Faults.failure("GitHub", failed(failure), write, missing);
        }

        private static Faults.Failed failed(GitHubException failure) {
            return new Faults.Failed(
                    fault(failure.kind()),
                    failure.status(),
                    failure.delay(),
                    said(failure),
                    failure);
        }

        private static @Nullable String said(GitHubException failure) {
            final ForgeAnswer answer = failure.answer();
            return answer == null ? null : answer.rendered();
        }
    }
}
