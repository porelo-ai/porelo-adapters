package org.fuin.porelo.build.http.directory;

import java.util.List;
import org.fuin.porelo.build.api.DirectoryReader;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.OptionalAccess;
import org.fuin.porelo.build.api.PersonProfile;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.RepositoryPage;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.build.http.FailureLog;
import org.jspecify.annotations.Nullable;

/**
 * A {@link DirectoryReader} that serves each function from a forge's {@link ForgeDirectory}, a
 * failure of it answered as {@link DirectoryRefusals} names. A reader implements it by giving the
 * forge's directory; which functions it serves is its describe's, and one the forge lacks answers
 * {@code NotSupported}.
 */
public interface DirectoryServing extends DirectoryReader {

    /**
     * Returns the forge's directory.
     *
     * @return It.
     */
    ForgeDirectory forgeDirectory();

    /**
     * Returns the log a failed call is written to.
     *
     * @return It.
     */
    FailureLog failures();

    @Override
    default PersonProfile profile(final OptionalAccess access, final String login) {
        return DirectoryRefusals.answering(
                failures(),
                "Profile",
                access.token(),
                () -> forgeDirectory().profile(access.api(), access.token(), login));
    }

    @Override
    default List<String> keys(final OptionalAccess access, final String login, final KeyKind kind) {
        return DirectoryRefusals.answering(
                failures(),
                "Keys",
                access.token(),
                () -> forgeDirectory().keys(access.api(), access.token(), login, kind));
    }

    @Override
    default List<String> hostKeys(final String api) {
        return DirectoryRefusals.answering(
                failures(), "HostKeys", null, () -> forgeDirectory().hostKeys(api));
    }

    @Override
    default Role membership(
            final ForgeAccess access, final String organization, final @Nullable String login) {
        return DirectoryRefusals.answering(
                failures(),
                "Membership",
                access.token(),
                () ->
                        forgeDirectory()
                                .membership(access.api(), access.token(), organization, login));
    }

    @Override
    default List<TokenReach> reach(
            final ForgeAccess access, final String organization, final String repository) {
        return DirectoryRefusals.answering(
                failures(),
                "Reach",
                access.token(),
                () ->
                        forgeDirectory()
                                .reach(access.api(), access.token(), organization, repository));
    }

    @Override
    default RepositoryPage repositories(
            final ForgeAccess access, final String organization, final @Nullable String cursor) {
        return DirectoryRefusals.answering(
                failures(),
                "Repositories",
                access.token(),
                () ->
                        forgeDirectory()
                                .repositories(access.api(), access.token(), organization, cursor));
    }

    @Override
    default ReachablePage reachable(
            final ForgeAccess access,
            final @Nullable String search,
            final @Nullable String cursor) {
        return DirectoryRefusals.answering(
                failures(),
                "Reachable",
                access.token(),
                () -> forgeDirectory().reachable(access.api(), access.token(), search, cursor));
    }

    @Override
    default boolean installation(final ForgeAccess access) {
        return DirectoryRefusals.answering(
                failures(),
                "Installation",
                access.token(),
                () -> forgeDirectory().installation(access.api(), access.token()));
    }

    @Override
    default @Nullable String revision(final ForgeAccess access, final String repository) {
        return DirectoryRefusals.answering(
                failures(),
                "Revision",
                access.token(),
                () -> forgeDirectory().revision(access.api(), access.token(), repository));
    }
}
