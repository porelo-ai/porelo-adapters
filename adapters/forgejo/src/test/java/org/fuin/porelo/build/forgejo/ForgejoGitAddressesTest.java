package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;

import org.fuin.porelo.build.forgejo.review.ForgejoInstance;
import org.junit.jupiter.api.Test;

/** Where the Forgejo describe says its instances host git. */
class ForgejoGitAddressesTest {

    @Test
    void aHostsOwnForgeOnTheLoopbackInterfaceIsAnInstanceAtAnyPort() {
        // The host's own Forgejo answers over http at a port of its own, which a fixed form misses.
        assertThat(ForgejoReader.DESCRIPTION.gitAddresses())
                .contains(
                        "http://127.0.0.1:<port>/",
                        "http://[::1]:<port>/",
                        "http://localhost:<port>/");
    }

    @Test
    void noHostButTheLoopbackOneIsAnInstanceOverHttp() {
        // A form over http for any host would let a token travel in the clear off the machine.
        assertThat(ForgejoReader.DESCRIPTION.gitAddresses())
                .filteredOn(form -> form.startsWith("http://"))
                .containsExactlyInAnyOrderElementsOf(
                        ForgejoInstance.LOOPBACK.stream()
                                .map(host -> "http://" + host + ":<port>/")
                                .toList());
    }

    @Test
    void anyHostIsAnInstanceOverHttps() {
        assertThat(ForgejoReader.DESCRIPTION.gitAddresses()).contains("https://<host>/");
    }
}
