package org.fuin.porelo.build.http.directory;

import java.util.List;
import org.fuin.porelo.build.api.DirectoryReader.KeyKind;
import org.fuin.porelo.build.api.DirectoryReader.Role;
import org.fuin.porelo.build.api.PersonProfile;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.RepositoryPage;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * The directory reads of one forge, each naming the instance by its web address and carrying the
 * token lent for the call, and failing with a {@link DirectoryFailure}.
 */
public interface ForgeDirectory {

    /**
     * Reads a person's public profile.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call, or {@code null}.
     * @param login The login.
     * @return The profile.
     */
    PersonProfile profile(String api, @Nullable String token, String login);

    /**
     * Lists a person's public Ed25519 keys of one kind.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call, or {@code null}.
     * @param login The login.
     * @param kind Which keys.
     * @return Each as {@code ssh-ed25519 <base64>}.
     */
    List<String> keys(String api, @Nullable String token, String login, KeyKind kind);

    /**
     * Lists the SSH host keys the forge publishes for the host its repositories are reached at.
     *
     * @param api The instance's web address.
     * @return Each as {@code <type> <base64>}; empty when the forge publishes none.
     * @throws FunctionNotSupported When the adapter does not serve the function, as this default.
     */
    default List<String> hostKeys(String api) {
        throw new FunctionNotSupported("host-keys");
    }

    /**
     * Tells how a person stands in an organization.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The organization.
     * @param login The person, or {@code null} for the account the token stands for.
     * @return The role.
     */
    Role membership(String api, String token, String organization, @Nullable String login);

    /**
     * Tells how far the token reaches, changing nothing.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The organization.
     * @param repository A repository of it.
     * @return One reach per need, in order.
     */
    List<TokenReach> reach(String api, String token, String organization, String repository);

    /**
     * Lists one page of an organization's repositories.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param organization The organization.
     * @param cursor Where to start, or {@code null}.
     * @return The page.
     */
    RepositoryPage repositories(
            String api, String token, String organization, @Nullable String cursor);

    /**
     * Lists one page of the repositories the token reaches, across owners.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param search What a repository's full name holds, case ignored, or {@code null}.
     * @param cursor Where to start, or {@code null}.
     * @return The page; it may hold no row and still name the next.
     */
    ReachablePage reachable(
            String api, String token, @Nullable String search, @Nullable String cursor);

    /**
     * Tells whether an installation token sees at least one repository.
     *
     * @param api The instance's web address.
     * @param token The installation token lent for this call.
     * @return Whether it does.
     */
    boolean installation(String api, String token);

    /**
     * Reads the newest commit of a repository's default branch.
     *
     * @param api The instance's web address.
     * @param token The token lent for this call.
     * @param repository The repository's address.
     * @return The full commit id; {@code null} for an empty repository.
     */
    @Nullable String revision(String api, String token, String repository);
}
