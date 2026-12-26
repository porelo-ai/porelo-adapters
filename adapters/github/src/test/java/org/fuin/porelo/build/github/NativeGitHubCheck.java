package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The native program, started as Porelo starts it, refuses an address in the clear over its socket.
 * It takes https alone, so its calls are tested on the JVM. Run by the native profile after the
 * image is built and by nothing else: without the program it fails, and it never takes the JVM's.
 */
class NativeGitHubCheck {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef01234567";

    @TempDir Path scratch;

    @Test
    void anAddressInTheClearIsRefusedOverTheSocketAndNeverConnected() throws Exception {
        final Path program = Path.of(System.getProperty("porelo.adapter.native", ""));
        assertThat(program.isAbsolute() && Files.isRegularFile(program))
                .as("the native program '%s' is built", program)
                .isTrue();
        try (ServerSocket forge = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                InstalledReviewReader reader =
                        new InstalledReviewReader(
                                "github",
                                JavaExecutable.catalog(
                                        Files.createDirectory(scratch.resolve("c")),
                                        "github",
                                        program),
                                scratch.resolve("a").resolve("s"),
                                address -> () -> {})) {
            final String web = "http://127.0.0.1:" + forge.getLocalPort() + "/";

            final Throwable refused =
                    catchThrowable(() -> reader.account(new ForgeAccess(web, TOKEN)));

            assertThat(refused)
                    .as("the program's own words reach the caller, without the token")
                    .extracting(Throwable::getMessage, InstanceOfAssertFactories.STRING)
                    .contains("the instance's web address, https://")
                    .doesNotContain(TOKEN);
            forge.setSoTimeout(200);
            assertThat(catchThrowable(forge::accept))
                    .as("nobody connected to the address")
                    .isInstanceOf(SocketTimeoutException.class);
        }
    }
}
