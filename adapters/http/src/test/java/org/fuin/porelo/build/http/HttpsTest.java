package org.fuin.porelo.build.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Guards access to a local forge without trusting an unrelated certificate authority. */
class HttpsTest {

    @TempDir static Path directory;

    private static HttpsServer server;

    @BeforeAll
    static void serveWithAFreshCertificate() throws Exception {
        final SSLContext context = new TestCertificates(directory).serverContext();
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.createContext(
                "/verdict",
                exchange -> {
                    final byte[] body = "verdict".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(200, body.length);
                    try (OutputStream out = exchange.getResponseBody()) {
                        out.write(body);
                    }
                });
        server.start();
    }

    @AfterAll
    static void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void theConfiguredAuthorityLetsTheLocalForgeAnswer() throws Exception {
        // Refusing the account's authority prevents a build verdict from reaching the task.
        final HttpResponse<byte[]> answer = get(directory.resolve("ca.pem"));

        assertThat(answer.statusCode())
                .as("the local forge answers over trusted TLS")
                .isEqualTo(200);
        assertThat(new String(answer.body(), StandardCharsets.UTF_8))
                .as("the answer is read through the shared transport")
                .isEqualTo("verdict");
    }

    @Test
    void aMissingFileDoesNotTrustTheLocalForge() {
        assertThatThrownBy(() -> get(directory.resolve("absent.pem")))
                .as("a private forge is refused until its authority is configured")
                .isInstanceOf(SSLHandshakeException.class);
    }

    @Test
    void aDirectoryDoesNotAddAnyAuthority() {
        assertThatThrownBy(() -> get(directory))
                .as("only a regular certificate file may add trust")
                .isInstanceOf(SSLHandshakeException.class);
    }

    @Test
    void anUnrelatedAuthorityDoesNotTrustTheLocalForge() throws Exception {
        assertThatThrownBy(() -> get(directory.resolve("other.pem")))
                .as("adding one authority must not trust certificates signed by another")
                .isInstanceOf(SSLHandshakeException.class);
    }

    @Test
    void everyAuthorityInTheBundleCanAuthenticateTheForge() throws Exception {
        final Path bundle = directory.resolve("bundle.pem");
        Files.writeString(
                bundle,
                Files.readString(directory.resolve("other.pem"))
                        + Files.readString(directory.resolve("ca.pem")));

        assertThat(get(bundle).statusCode())
                .as("the CA is trusted even when it is not the bundle's first certificate")
                .isEqualTo(200);
    }

    private static HttpResponse<byte[]> get(final Path certificates) throws Exception {
        return Transport.trusting(certificates, LimitFactors.DEFAULT)
                .send(
                        HttpRequest.newBuilder(verdict()).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
    }

    private static URI verdict() {
        return URI.create("https://127.0.0.1:" + server.getAddress().getPort() + "/verdict");
    }
}
