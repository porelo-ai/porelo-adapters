package org.fuin.porelo.build.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import javax.net.ssl.SSLContext;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Guards against silently ignoring a broken authority file or reading the wrong account's file. */
class TrustedCertificatesTest {

    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "not a certificate",
                "-----BEGIN CERTIFICATE-----\ninvalid\n-----END CERTIFICATE-----\n"
            })
    void anInvalidCertificateFileStopsTheReaderWithAUsefulMessage(final String contents)
            throws Exception {
        final Path file = Files.writeString(directory.resolve("ca-certificates.pem"), contents);

        assertThatThrownBy(() -> Transport.trusting(file, LimitFactors.DEFAULT))
                .as("a broken authority configuration must stop the reader and explain the repair")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(file.toString())
                .hasMessageContaining("put the authority's PEM certificate there")
                .hasMessageContaining("remove the file");
    }

    @Test
    void aMissingFileKeepsTheDefaultTlsContext() throws Exception {
        assertThat(TrustedCertificates.context(directory.resolve("absent.pem")))
                .as("absent account authorities preserve the default TLS policy")
                .isSameAs(SSLContext.getDefault());
    }

    @Test
    void aDirectoryKeepsTheDefaultTlsContext() throws Exception {
        assertThat(TrustedCertificates.context(directory))
                .as("a directory is not an authority bundle")
                .isSameAs(SSLContext.getDefault());
    }

    @Test
    void anAbsoluteXdgConfigHomeSelectsTheAuthorityFile() {
        assertThat(
                        TrustedCertificates.file(
                                Map.of("XDG_CONFIG_HOME", directory.toString()),
                                "/elsewhere",
                                "Linux"))
                .as("an absolute XDG config path is used without consulting HOME")
                .isEqualTo(directory.resolve("porelo/ca-certificates.pem"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"relative", ".", ""})
    void aRelativeOrEmptyXdgConfigHomeFallsBackToHome(final String configured) {
        assertThat(
                        TrustedCertificates.file(
                                Map.of("HOME", directory.toString(), "XDG_CONFIG_HOME", configured),
                                "/elsewhere",
                                "Linux"))
                .as("a relative XDG path must not load authorities from the working directory")
                .isEqualTo(directory.resolve(".config/porelo/ca-certificates.pem"));
    }

    @Test
    void anAbsentXdgConfigHomeFallsBackToHome() {
        assertThat(
                        TrustedCertificates.file(
                                Map.of("HOME", directory.toString()), "/elsewhere", "Linux"))
                .as("the account's conventional config directory supplies the authorities")
                .isEqualTo(directory.resolve(".config/porelo/ca-certificates.pem"));
    }

    @Test
    void anAbsentHomeTakesTheAccountsHomeDirectory() {
        assertThat(TrustedCertificates.file(Map.of(), directory.toString(), "Linux"))
                .as("a host starts adapters in a cleared environment and they must still start")
                .isEqualTo(directory.resolve(".config/porelo/ca-certificates.pem"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"relative", ".", ""})
    void aRelativeOrEmptyHomeTakesTheAccountsHomeDirectory(final String home) {
        assertThat(TrustedCertificates.file(Map.of("HOME", home), directory.toString(), "Linux"))
                .as("a relative HOME must not load authorities from the working directory")
                .isEqualTo(directory.resolve(".config/porelo/ca-certificates.pem"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"relative", "?", ""})
    void noAbsoluteHomeAnywhereStopsTheAdapterSayingWhy(final String account) {
        assertThatThrownBy(() -> TrustedCertificates.file(Map.of(), account, "Linux"))
                .as("without an account directory the authorities cannot be found")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no absolute home directory");
    }

    @Test
    void aMacTakesTheSamePlaceAsLinux() {
        assertThat(
                        TrustedCertificates.file(
                                Map.of("HOME", directory.toString()), "/elsewhere", "Mac OS X"))
                .as("on macOS the authorities lie where they lie on Linux")
                .isEqualTo(directory.resolve(".config/porelo/ca-certificates.pem"));
    }

    @Test
    void windowsTakesTheAccountsApplicationData() {
        assertThat(
                        TrustedCertificates.file(
                                Map.of(
                                        "APPDATA",
                                        directory.toString(),
                                        "XDG_CONFIG_HOME",
                                        directory.resolve("xdg").toString(),
                                        "HOME",
                                        directory.resolve("home").toString()),
                                directory.resolve("account").toString(),
                                "Windows Server 2025"))
                .as("on Windows APPDATA alone names the place of the authorities")
                .isEqualTo(directory.resolve("porelo/ca-certificates.pem"));
    }

    @Test
    void windowsWithoutApplicationDataStopsTheAdapterSayingWhy() {
        assertThatThrownBy(
                        () ->
                                TrustedCertificates.file(
                                        Map.of("HOME", directory.toString()),
                                        directory.toString(),
                                        "Windows 11"))
                .as("the person's authorities must not be passed over in silence")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APPDATA is not set")
                .hasMessageContaining("ca-certificates.pem");
    }

    @ParameterizedTest
    @ValueSource(strings = {"relative", ".", ""})
    void aRelativeOrEmptyApplicationDataStopsTheAdapterSayingWhy(final String configured) {
        assertThatThrownBy(
                        () ->
                                TrustedCertificates.file(
                                        Map.of("APPDATA", configured),
                                        directory.toString(),
                                        "Windows 11"))
                .as("a relative APPDATA must not load authorities from the working directory")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APPDATA is '" + configured + "'");
    }

    @Test
    void aPlaceThatIsNoPathStopsTheAdapterSayingWhy() {
        final String none = "a\0b";
        assertThatThrownBy(
                        () ->
                                TrustedCertificates.file(
                                        Map.of("APPDATA", none), "/elsewhere", "Windows 11"))
                .as("a value the system takes for no path is named as such")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("APPDATA is");
        assertThatThrownBy(() -> TrustedCertificates.file(Map.of("HOME", none), none, "Linux"))
                .as("an account whose home directory is no path is named as such")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no absolute home directory");
    }
}
