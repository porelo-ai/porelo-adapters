package org.fuin.porelo.build.http.directory;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DirectoryFailureTest {

    @Test
    void aWaitIsRoundedUpToWholeSeconds() {
        assertThat(DirectoryFailure.seconds(Duration.ofMillis(1))).isEqualTo(1);
        assertThat(DirectoryFailure.seconds(Duration.ofMillis(2000))).isEqualTo(2);
        assertThat(DirectoryFailure.seconds(null)).isZero();
    }

    @Test
    void errorsAreNamedAsTheServiceSpellsThem() {
        assertThat(DirectoryFailure.Kind.NO_SUCH_ORGANIZATION.error())
                .isEqualTo("NoSuchOrganization");
        assertThat(
                        new DirectoryFailure(DirectoryFailure.Kind.NOT_SUPPORTED, "installation")
                                .function())
                .isEqualTo("installation");
    }
}
