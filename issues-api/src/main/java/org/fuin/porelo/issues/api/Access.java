package org.fuin.porelo.issues.api;

import java.net.URI;
import org.jspecify.annotations.Nullable;

/**
 * Where a tracker is reached and the token lent for it. An implementation sends the token with its
 * requests and keeps it nowhere else.
 *
 * @param api the tracker's API address, or null for the tracker's public one
 * @param token the token
 */
public record Access(@Nullable URI api, String token) {

    /** Refuses a blank token. */
    public Access {
        if (token.isBlank()) {
            throw new IllegalArgumentException("An access carries a token.");
        }
    }

    /** Never the token: an access ends up in a message, and a message in a log. */
    @Override
    public String toString() {
        return "Access[api=" + (api == null ? "the tracker's own" : api) + "]";
    }
}
