package org.fuin.porelo.build.http;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Map;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509TrustManager;
import org.jspecify.annotations.Nullable;

/** Adds the account's certificate authorities to the public TLS roots. */
final class TrustedCertificates {

    private static final String FILE = "porelo/ca-certificates.pem";

    private static final String REMEDY =
            "; put the authority's PEM certificate there, or remove the file";

    private TrustedCertificates() {}

    static Path file(
            final Map<String, String> environment, final String accountHome, final String system) {
        if (system.startsWith("Windows")) {
            return applicationData(environment.get("APPDATA")).resolve(FILE);
        }
        final String configured = environment.get("XDG_CONFIG_HOME");
        if (configured != null && absolute(configured)) {
            return Path.of(configured).resolve(FILE);
        }
        return home(environment.get("HOME"), accountHome).resolve(".config").resolve(FILE);
    }

    /** Refused when missing: passing it over would drop the person's authorities in silence. */
    private static Path applicationData(final @Nullable String variable) {
        if (variable != null && absolute(variable)) {
            return Path.of(variable);
        }
        throw new IllegalStateException(
                "no absolute application data directory to find "
                        + FILE
                        + " in: APPDATA is "
                        + (variable == null ? "not set" : "'" + variable + "'"));
    }

    /**
     * A host starts adapters in a cleared environment, so the account's own directory stands in.
     */
    private static Path home(final @Nullable String variable, final String accountHome) {
        if (variable != null && absolute(variable)) {
            return Path.of(variable);
        }
        if (absolute(accountHome)) {
            return Path.of(accountHome);
        }
        throw new IllegalStateException(
                "no absolute home directory to find "
                        + FILE
                        + " in: HOME is "
                        + (variable == null ? "not set" : "'" + variable + "'")
                        + " and the account's home directory is '"
                        + accountHome
                        + "'");
    }

    /** A value the system takes for no path at all is as good as a relative one. */
    private static boolean absolute(final String path) {
        try {
            return Path.of(path).isAbsolute();
        } catch (InvalidPathException ex) {
            return false;
        }
    }

    static SSLContext context(final Path file) {
        try {
            if (!Files.isRegularFile(file)) {
                return SSLContext.getDefault();
            }
            final Collection<? extends Certificate> added;
            try (InputStream in = Files.newInputStream(file)) {
                added = CertificateFactory.getInstance("X.509").generateCertificates(in);
            }
            if (added.isEmpty()) {
                throw new IllegalStateException(file + " holds no certificate" + REMEDY);
            }
            final KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            store.load(null, null);
            int index = 0;
            for (X509Certificate builtIn : builtIn().getAcceptedIssuers()) {
                store.setCertificateEntry("built-in-" + index++, builtIn);
            }
            for (Certificate each : added) {
                store.setCertificateEntry("added-" + index++, each);
            }
            final TrustManagerFactory factory = TrustManagerFactory.getInstance("PKIX");
            factory.init(store);
            final SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, factory.getTrustManagers(), null);
            return context;
        } catch (IOException | GeneralSecurityException ex) {
            throw new IllegalStateException(
                    "cannot read the certificates in " + file + ": " + ex.getMessage() + REMEDY,
                    ex);
        }
    }

    private static X509TrustManager builtIn() throws GeneralSecurityException {
        final TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init((KeyStore) null);
        for (TrustManager manager : factory.getTrustManagers()) {
            if (manager instanceof X509TrustManager x509) {
                return x509;
            }
        }
        throw new GeneralSecurityException("the default trust store has no X.509 trust manager");
    }
}
