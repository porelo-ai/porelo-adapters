package org.fuin.porelo.simulated.model;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/** Reads the certificate and its key from PEM files. */
final class PemFiles {

    private static final Pattern PKCS8 =
            Pattern.compile("-----BEGIN PRIVATE KEY-----([^-]+)-----END PRIVATE KEY-----");

    private PemFiles() {}

    static SSLContext read(final Path certificate, final Path key) throws UnusableInput {
        final Certificate[] chain = chain(certificate);
        final PrivateKey secret = key(key, chain[0].getPublicKey().getAlgorithm());
        try {
            if (!belongTogether(chain[0].getPublicKey(), secret)) {
                throw new UnusableInput(key + ": is no key for the certificate");
            }
            final KeyStore store = KeyStore.getInstance("PKCS12");
            store.load(null, null);
            store.setKeyEntry("model", secret, new char[0], chain);
            final KeyManagerFactory keys =
                    KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store, new char[0]);
            final SSLContext context = SSLContext.getInstance("TLS");
            context.init(keys.getKeyManagers(), null, null);
            return context;
        } catch (final GeneralSecurityException | IOException refused) {
            throw new UnusableInput(certificate + " and " + key + ": cannot be used together");
        }
    }

    /** A foreign key would show only as a failed handshake, which no test could explain. */
    private static boolean belongTogether(final PublicKey certificate, final PrivateKey key)
            throws GeneralSecurityException {
        final String algorithm =
                switch (certificate.getAlgorithm()) {
                    case "RSA" -> "SHA256withRSA";
                    case "EC" -> "SHA256withECDSA";
                    default -> certificate.getAlgorithm();
                };
        final byte[] probe = {1, 2, 3};
        final Signature signing = Signature.getInstance(algorithm);
        signing.initSign(key);
        signing.update(probe);
        final Signature verifying = Signature.getInstance(algorithm);
        verifying.initVerify(certificate);
        verifying.update(probe);
        return verifying.verify(signing.sign());
    }

    private static Certificate[] chain(final Path file) throws UnusableInput {
        try (InputStream content = Files.newInputStream(file)) {
            final Certificate[] chain =
                    CertificateFactory.getInstance("X.509")
                            .generateCertificates(content)
                            .toArray(Certificate[]::new);
            if (chain.length > 0) {
                return chain;
            }
        } catch (final IOException | GeneralSecurityException refused) {
            throw new UnusableInput(
                    file + ": cannot be read (" + refused.getClass().getSimpleName() + ")");
        }
        throw new UnusableInput(file + ": holds no certificate in PEM");
    }

    private static PrivateKey key(final Path file, final String algorithm) throws UnusableInput {
        final String content;
        try {
            content = Files.readString(file);
        } catch (final IOException refused) {
            throw new UnusableInput(
                    file + ": cannot be read (" + refused.getClass().getSimpleName() + ")");
        }
        final Matcher pem = PKCS8.matcher(content);
        if (pem.find()) {
            try {
                return KeyFactory.getInstance(algorithm)
                        .generatePrivate(
                                new PKCS8EncodedKeySpec(
                                        Base64.getMimeDecoder().decode(pem.group(1))));
            } catch (final GeneralSecurityException | IllegalArgumentException refused) {
                throw new UnusableInput(file + ": is no key for the certificate");
            }
        }
        throw new UnusableInput(file + ": holds no key in PKCS#8 (BEGIN PRIVATE KEY)");
    }
}
