package org.fuin.porelo.build.http.admin;

import java.util.List;
import org.fuin.porelo.build.api.AdminWriter;
import org.fuin.porelo.build.api.DeployKeyAdded;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.RepositoryCreated;
import org.fuin.porelo.build.http.FailureLog;

/**
 * An {@link AdminWriter} that serves each function from a forge's {@link ForgeAdmin}, a failure of
 * it answered as {@link AdminRefusals} names. A reader implements it by giving the forge's
 * administration; which functions it serves is its describe's.
 */
public interface AdminServing extends AdminWriter {

    /**
     * Returns the forge's administration.
     *
     * @return It.
     */
    ForgeAdmin forgeAdmin();

    /**
     * Returns the log a failed call is written to.
     *
     * @return It.
     */
    FailureLog failures();

    @Override
    default List<org.fuin.porelo.build.api.DeployKey> deployKeys(
            final ForgeAccess access, final String repository) {
        return AdminRefusals.answering(
                failures(),
                "DeployKeys",
                access.token(),
                () ->
                        forgeAdmin().deployKeys(access.api(), access.token(), repository).stream()
                                .map(
                                        key ->
                                                new org.fuin.porelo.build.api.DeployKey(
                                                        key.id(),
                                                        key.title(),
                                                        key.key(),
                                                        key.readOnly()))
                                .toList());
    }

    @Override
    default DeployKeyAdded addDeployKey(
            final ForgeAccess access,
            final String repository,
            final String title,
            final String key,
            final boolean readOnly) {
        return AdminRefusals.answering(
                failures(),
                "AddDeployKey",
                access.token(),
                () -> {
                    final DeployKeys.Added added =
                            forgeAdmin()
                                    .addDeployKey(
                                            access.api(),
                                            access.token(),
                                            repository,
                                            title,
                                            key,
                                            readOnly);
                    return new DeployKeyAdded(added.id(), added.added());
                });
    }

    @Override
    default void removeDeployKey(
            final ForgeAccess access, final String repository, final String id) {
        AdminRefusals.answering(
                failures(),
                "RemoveDeployKey",
                access.token(),
                () -> {
                    forgeAdmin().removeDeployKey(access.api(), access.token(), repository, id);
                    return id;
                });
    }

    @Override
    default RepositoryCreated createRepository(
            final ForgeAccess access,
            final String organization,
            final String name,
            final boolean isPrivate) {
        return AdminRefusals.answering(
                failures(),
                "CreateRepository",
                access.token(),
                () -> {
                    final RepositoryMaker.Made made =
                            forgeAdmin()
                                    .createRepository(
                                            access.api(),
                                            access.token(),
                                            organization,
                                            name,
                                            isPrivate);
                    return new RepositoryCreated(made.url(), made.created());
                });
    }
}
