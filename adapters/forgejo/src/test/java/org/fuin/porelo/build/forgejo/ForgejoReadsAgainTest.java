package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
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
 * The services without a pace of their own give their answer though Forgejo failed once. Harm: one
 * dropped answer fails a build's, a review's or a directory's call.
 */
@Timeout(60)
class ForgejoReadsAgainTest {

    private static final String TOKEN = "lent-token-0123456789";

    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    private final AtomicInteger arrived = new AtomicInteger();

    private final ForgejoReader reader =
            new ForgejoReader(
                    limits -> ForgejoReader.Clients.overNetwork(limits, Telemetry.off()),
                    Clock.systemUTC(),
                    LimitFactors.parse("retries=0.1"));

    private HttpServer forge;

    private String web = "";

    @BeforeEach
    void serve() throws IOException {
        forge = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        forge.createContext("/", this::answer);
        forge.start();
        web = "http://127.0.0.1:" + forge.getAddress().getPort() + "/";
    }

    @AfterEach
    void stop() {
        forge.stop(0);
    }

    @Test
    void aBuildReadGivesItsAnswer() {
        final Target target = new Target(web + "acme/app.git", web + "api/v1", TOKEN);

        assertThat(reader.head(target, "main")).as("the head").contains(COMMIT);
        assertThat(arrived).as("the failed try and the answered one").hasValue(2);
    }

    @Test
    void aReviewReadGivesItsAnswer() {
        assertThat(reader.account(new ForgeAccess(web, TOKEN))).as("the account").isNotNull();
        assertThat(arrived)
                .as("one try more than an instance that never fails")
                .hasValueGreaterThan(1);
    }

    @Test
    void aDirectoryReadGivesItsAnswer() {
        assertThat(reader.reachable(new ForgeAccess(web, TOKEN), null, null)).isNotNull();
        assertThat(arrived).hasValueGreaterThan(1);
    }

    private void answer(final HttpExchange exchange) throws IOException {
        final boolean fails = arrived.getAndIncrement() == 0;
        final String path = exchange.getRequestURI().getPath();
        final String body;
        if (fails) {
            body = "{\"message\":\"bad gateway\"}";
        } else if (path.contains("/branches/")) {
            body =
                    "{\"name\":\"main\",\"commit\":{\"sha\":\""
                            + COMMIT
                            + "\",\"id\":\""
                            + COMMIT
                            + "\"}}";
        } else if (path.contains("/git/")) {
            body =
                    "{\"ref\":\"refs/heads/main\",\"object\":{\"type\":\"commit\",\"sha\":\""
                            + COMMIT
                            + "\"}}";
        } else if (path.endsWith("/user")) {
            body = "{\"login\":\"ann\",\"id\":1,\"type\":\"User\"}";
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
