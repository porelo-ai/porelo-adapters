package org.fuin.porelo.build.github;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The services without a pace of their own give their answer though GitHub failed once. Harm: one
 * dropped answer fails a build's, a review's or a directory's call.
 */
@Timeout(60)
class GitHubReadsAgainTest {

    private static final String TOKEN = "lent-token-0123456789";

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private final AtomicInteger arrived = new AtomicInteger();

    private GitHubReader reader;

    private HttpServer forge;

    @BeforeEach
    void serve() throws IOException {
        forge = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        forge.createContext("/", this::answer);
        forge.start();
        final String web = "http://127.0.0.1:" + forge.getAddress().getPort() + "/";
        reader =
                new GitHubReader(
                        limits ->
                                new LoopbackClients(
                                        GitHubClients.overNetwork(limits, Telemetry.off()), web),
                        Clock.systemUTC(),
                        LimitFactors.parse("retries=0.1"));
    }

    @AfterEach
    void stop() {
        forge.stop(0);
    }

    @Test
    void aBuildReadGivesItsAnswer() {
        final Target target =
                new Target("https://ghe.example/acme/app.git", "https://ghe.example/api/v3", TOKEN);

        assertThat(reader.head(target, "main")).as("the head").contains(COMMIT);
        assertThat(arrived).as("the failed try and the answered one").hasValue(2);
    }

    @Test
    void aReviewReadGivesItsAnswer() {
        assertThat(reader.account(new ForgeAccess("https://ghe.example/", TOKEN)))
                .as("the account")
                .isNotNull();
        assertThat(arrived)
                .as("one try more than an instance that never fails")
                .hasValueGreaterThan(1);
    }

    @Test
    void aDirectoryReadGivesItsAnswer() {
        assertThat(reader.reachable(new ForgeAccess("https://ghe.example/", TOKEN), null, null))
                .isNotNull();
        assertThat(arrived).hasValueGreaterThan(1);
    }

    /** The fields GitHub always sends of a user. */
    private static String user() {
        final StringBuilder json =
                new StringBuilder("{\"login\":\"ann\",\"node_id\":\"U\",\"type\":\"User\"");
        for (final String url :
                List.of(
                        "avatar_url",
                        "url",
                        "html_url",
                        "followers_url",
                        "following_url",
                        "gists_url",
                        "starred_url",
                        "subscriptions_url",
                        "organizations_url",
                        "repos_url",
                        "events_url",
                        "received_events_url")) {
            json.append(",\"").append(url).append("\":\"https://ghe.example/x\"");
        }
        for (final String number :
                List.of("id", "public_repos", "public_gists", "followers", "following")) {
            json.append(",\"").append(number).append("\":1");
        }
        for (final String empty :
                List.of(
                        "gravatar_id",
                        "name",
                        "company",
                        "blog",
                        "location",
                        "email",
                        "hireable",
                        "bio")) {
            json.append(",\"").append(empty).append("\":null");
        }
        return json.append(
                        ",\"site_admin\":false,\"created_at\":\"2026-01-01T00:00:00Z\","
                                + "\"updated_at\":\"2026-01-01T00:00:00Z\"}")
                .toString();
    }

    private void answer(final HttpExchange exchange) throws IOException {
        final boolean fails = arrived.getAndIncrement() == 0;
        final String path = exchange.getRequestURI().getPath();
        final String body;
        if (fails) {
            body = "{\"message\":\"bad gateway\"}";
        } else if (path.endsWith("/user")) {
            body = user();
        } else if (path.contains("/git/")) {
            body =
                    "{\"ref\":\"refs/heads/main\",\"node_id\":\"R\",\"url\":\"u\",\"object\":{\"url\":\"u\",\"type\":\"commit\",\"sha\":\""
                            + COMMIT
                            + "\"}}";
        } else {
            body = "[]";
        }
        final byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(fails ? 502 : 200, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
