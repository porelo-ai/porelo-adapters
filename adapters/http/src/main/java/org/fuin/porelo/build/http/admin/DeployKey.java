package org.fuin.porelo.build.http.admin;

/**
 * A deploy key as the contract names it.
 *
 * @param id The forge's id, a positive decimal number.
 * @param title What the forge lists it as.
 * @param key The public key, its type and base64, and a comment if the forge kept one.
 * @param readOnly Whether it may only read.
 */
public record DeployKey(String id, String title, String key, boolean readOnly) {

    @Override
    public String toString() {
        // The key is not a secret, but it is never written to a log line.
        return "DeployKey[id=" + id + "]";
    }
}
