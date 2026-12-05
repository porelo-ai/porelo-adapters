package org.fuin.porelo.build.http.directory;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class SshKeysTest {

    @Test
    void onlyEd25519KeysRemainWithoutTheirCommentsOrRepeats() {
        assertThat(
                        SshKeys.ed25519(
                                List.of(
                                        "ssh-rsa AAAAB3NzaC1yc2E me",
                                        "ssh-ed25519 AAAAC3Nza first comment",
                                        "  ssh-ed25519   AAAAC3Nza   again ",
                                        "ecdsa-sha2-nistp256 AAAAE2Vj x",
                                        "ssh-ed25519 not*base64",
                                        "ssh-ed25519",
                                        "",
                                        "ssh-ed25519 AAAAC3Nzb second")))
                .containsExactly("ssh-ed25519 AAAAC3Nza", "ssh-ed25519 AAAAC3Nzb");
    }
}
