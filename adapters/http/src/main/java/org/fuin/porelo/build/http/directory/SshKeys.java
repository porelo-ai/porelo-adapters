package org.fuin.porelo.build.http.directory;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/** Reduces the public keys a forge lists to the Ed25519 ones, each as Porelo names a key. */
public final class SshKeys {

    private static final Pattern BASE64 = Pattern.compile("[A-Za-z0-9+/]+={0,2}");

    private SshKeys() {}

    /**
     * Keeps the Ed25519 keys, without their comments and without a key twice.
     *
     * @param listed Public keys as an {@code authorized_keys} line, in the forge's order.
     * @return Each kept key as {@code ssh-ed25519 <base64>}, in that order.
     */
    public static List<String> ed25519(Iterable<String> listed) {
        final Set<String> kept = new LinkedHashSet<>();
        for (String line : listed) {
            final String[] parts = line.strip().split("\\s+");
            if (parts.length >= 2
                    && "ssh-ed25519".equals(parts[0])
                    && BASE64.matcher(parts[1]).matches()) {
                kept.add("ssh-ed25519 " + parts[1]);
            }
        }
        return List.copyOf(kept);
    }
}
