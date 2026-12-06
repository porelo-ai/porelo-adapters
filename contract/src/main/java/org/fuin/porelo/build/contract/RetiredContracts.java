package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.varlink.VarlinkClient;
import org.fuin.porelo.wire.varlink.VarlinkException;

/**
 * The version before each contract Porelo speaks is no longer served: neither described nor
 * callable.
 */
final class RetiredContracts {

    /** The interface of the version before each contract Porelo speaks. */
    static final List<String> RETIRED =
            ForgeContracts.KNOWN.stream()
                    .map(
                            known ->
                                    new ServiceContract(
                                                    known.name(),
                                                    known.contract(),
                                                    known.version() - 1,
                                                    List.of())
                                            .varlinkInterface())
                    .toList();

    private RetiredContracts() {}

    /**
     * Starts the adapter and asks its socket for each retired interface and for a call to it.
     *
     * @param executable The installed adapter.
     * @param scratch An owner-only scratch directory.
     * @throws Exception When the adapter cannot be started or asked.
     */
    static void check(final Path executable, final Path scratch) throws Exception {
        final Path socket = scratch.resolve("s").toAbsolutePath();
        ServiceProcess.serve(
                executable,
                scratch,
                UUID.randomUUID().toString(),
                client -> {
                    for (final String retired : RETIRED) {
                        retired(socket, retired);
                    }
                });
    }

    private static void retired(final Path socket, final String retired) throws Exception {
        try (VarlinkClient client = new VarlinkClient(socket)) {
            assertThatThrownBy(
                            () ->
                                    client.call(
                                            "org.varlink.service.GetInterfaceDescription",
                                            Map.of("interface", retired)))
                    .as("%s is not described", retired)
                    .isInstanceOfSatisfying(
                            VarlinkException.class,
                            refused ->
                                    assertThat(refused.getErrorName())
                                            .isEqualTo("org.varlink.service.InterfaceNotFound"));
        }
        try (VarlinkClient client = new VarlinkClient(socket)) {
            assertThatThrownBy(() -> client.call(retired + ".Head", Map.of()))
                    .as("%s answers no call", retired)
                    .isInstanceOfSatisfying(
                            VarlinkException.class,
                            refused ->
                                    assertThat(refused.getErrorName())
                                            .isEqualTo("org.varlink.service.MethodNotFound"));
        }
    }
}
