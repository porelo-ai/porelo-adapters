package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.fuin.porelo.build.api.DirectoryReader;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.InstalledDirectoryReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.OptionalAccess;
import org.fuin.porelo.build.api.PersonProfile;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.fuin.porelo.build.http.TestCertificates;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * The native program, started as Porelo starts it, asks a Forgejo stand-in over https whose
 * authority lies where the person puts one on this system. Run by the native profile after the
 * image is built and by nothing else: without the program it fails, and it never takes the JVM's.
 */
class NativeForgejoCheck {

    private static final String TOKEN = "0123456789abcdef0123456789abcdef01234567";

    private static final String KEY =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAABAgMEBQYHCAkKCwwNDg8QERITFBUWFxgZGhscHR4f";

    private static final Map<String, String> ANSWERS =
            Map.of(
                    "/api/v1/user", "{\"id\":7,\"login\":\"mira\"}",
                    "/api/v1/users/mira",
                            "{\"id\":7,\"login\":\"mira\",\"full_name\":\"Mira M\u00fcller\",\"email\":\"mira@example.org\"}",
                    "/api/v1/users/mira/keys", "[{\"id\":1,\"key\":\"" + KEY + " mira@laptop\"}]",
                    "/api/v1/users/mira/orgs/acme/permissions",
                            "{\"is_owner\":true,\"is_admin\":true,\"can_read\":true,\"can_write\":true}",
                    "/api/v1/orgs/acme", "{\"id\":9,\"name\":\"acme\",\"username\":\"acme\"}",
                    "/api/v1/repos/acme/app",
                            "{\"id\":11,\"name\":\"app\",\"full_name\":\"acme/app\"}");

    private final List<String> asked = new CopyOnWriteArrayList<>();

    @TempDir Path scratch;

    private HttpsServer server;

    private AdapterDirectory catalog;

    @BeforeEach
    void start() throws Exception {
        final Path program = Path.of(System.getProperty("porelo.adapter.native", ""));
        assertThat(program.isAbsolute() && Files.isRegularFile(program))
                .as("the native program '%s' is built", program)
                .isTrue();
        catalog =
                JavaExecutable.catalog(
                        Files.createDirectory(scratch.resolve("c")), "forgejo", program);
        serve(true);
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void theDirectoryIsAnsweredFromTheForgeOverTrustedTls() throws Exception {
        try (InstalledDirectoryReader reader = directory()) {
            assertThat(reader.profile(new OptionalAccess(web(), TOKEN), "mira"))
                    .as("the profile, its name beyond ASCII")
                    .isEqualTo(new PersonProfile("mira", "Mira M\u00fcller", "mira@example.org"));
            assertThat(
                            reader.keys(
                                    new OptionalAccess(web(), TOKEN),
                                    "mira",
                                    DirectoryReader.KeyKind.AUTHENTICATION))
                    .as("the login's keys")
                    .containsExactly(KEY);
            assertThat(reader.membership(new ForgeAccess(web(), TOKEN), "acme", null))
                    .as("the standing of the token's account")
                    .isEqualTo(DirectoryReader.Role.OWNER);
            assertThat(reader.reach(new ForgeAccess(web(), TOKEN), "acme", "app"))
                    .as("what the token reaches: the members, and of the writes nothing certain")
                    .extracting(TokenReach::state)
                    .containsExactly(
                            TokenReach.State.READY,
                            TokenReach.State.UNKNOWN,
                            TokenReach.State.UNKNOWN,
                            TokenReach.State.UNKNOWN);
        }
        assertThat(asked).as("each answer came from the forge").containsAll(ANSWERS.keySet());
    }

    @Test
    void theAccountOfATokenIsAnsweredFromTheForge() throws Exception {
        try (InstalledReviewReader reader =
                new InstalledReviewReader(
                        "forgejo",
                        catalog,
                        scratch.resolve("a").resolve("s"),
                        address -> () -> {})) {
            assertThat(reader.account(new ForgeAccess(web(), TOKEN)))
                    .as("whose the token is")
                    .isEqualTo(new ReviewAccount("7", "mira"));
        }
        assertThat(asked).as("the forge was asked").contains("/api/v1/user");
    }

    @Test
    void aForgeOfAnAuthorityNobodyPutThereGetsNoRequest() throws Exception {
        server.stop(0);
        serve(false);

        try (InstalledDirectoryReader reader = directory()) {
            assertThatThrownBy(
                            () -> reader.membership(new ForgeAccess(web(), TOKEN), "acme", "mira"))
                    .as("the forge's authority is not the one the person put there")
                    .isInstanceOf(ForgeDirectoryRefused.class)
                    .hasMessageNotContaining(TOKEN);
        }
        assertThat(asked).as("no request, so no token, reached that forge").isEmpty();
    }

    private InstalledDirectoryReader directory() {
        return new InstalledDirectoryReader("forgejo", catalog, scratch.resolve("a").resolve("s"));
    }

    private String web() {
        return "https://127.0.0.1:" + server.getAddress().getPort() + "/";
    }

    /** Serves with a fresh authority, put at this system's place when it is to be trusted. */
    private void serve(final boolean trusted) throws Exception {
        final Path keys = Files.createTempDirectory(scratch, "k");
        final TestCertificates certificates = new TestCertificates(keys);
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(certificates.serverContext()));
        server.createContext("/", this::answer);
        server.start();
        if (trusted) {
            final boolean windows = System.getProperty("os.name").startsWith("Windows");
            final Path place =
                    Path.of(System.getenv(windows ? "APPDATA" : "XDG_CONFIG_HOME"), "porelo");
            assertThat(place.normalize().startsWith(Path.of("target").toAbsolutePath()))
                    .as("a folder of this build, never the account's own")
                    .isTrue();
            Files.createDirectories(place);
            Files.copy(
                    keys.resolve("ca.pem"),
                    place.resolve("ca-certificates.pem"),
                    StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void answer(final HttpExchange exchange) throws IOException {
        final String path = exchange.getRequestURI().getPath();
        asked.add(path);
        final boolean lent =
                String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"))
                        .endsWith(TOKEN);
        final String known = ANSWERS.get(path);
        final byte[] body =
                (lent && known != null ? known : "{\"message\":\"refused\"}")
                        .getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(!lent ? 401 : known == null ? 404 : 200, body.length);
        try (var out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
