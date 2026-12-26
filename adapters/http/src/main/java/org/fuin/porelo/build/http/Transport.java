package org.fuin.porelo.build.http;

import java.net.http.HttpClient;
import java.nio.file.Path;
import java.time.Duration;
import org.fuin.porelo.wire.LimitFactors;

/**
 * The transport an adapter hands its forge client: it trusts the public roots and the authorities
 * in the account's {@code porelo/ca-certificates.pem}, follows no redirect and bounds each connect.
 */
public final class Transport {

    /**
     * The most bytes a forge's successful answer may have before it is parsed; one larger is
     * refused, so a forge cannot make the adapter hold an answer of any size in memory.
     */
    public static final int MOST_ANSWER_BYTES = 32 * 1024 * 1024;

    /** How long a connection may take to open, before {@code limits.services}. */
    public static final Duration CONNECT = Duration.ofSeconds(15);

    private Transport() {}

    /**
     * Returns the transport, trusting the account's configured authorities too.
     *
     * @param limits The time factors, whose {@code services} scales the connect bound.
     * @return The client.
     * @throws IllegalStateException When the certificates cannot be read or contain no certificate.
     */
    public static HttpClient trusting(final LimitFactors limits) {
        return trusting(
                TrustedCertificates.file(
                        System.getenv(),
                        System.getProperty("user.home", ""),
                        System.getProperty("os.name", "")),
                limits);
    }

    /**
     * Returns the transport, trusting the given authorities too.
     *
     * @param certificates The account's PEM certificates; a missing regular file adds no authority.
     * @param limits The time factors, whose {@code services} scales the connect bound.
     * @return The client.
     * @throws IllegalStateException When the certificates cannot be read or contain no certificate.
     */
    public static HttpClient trusting(final Path certificates, final LimitFactors limits) {
        return HttpClient.newBuilder()
                .sslContext(TrustedCertificates.context(certificates))
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(limits.services(CONNECT))
                .build();
    }
}
