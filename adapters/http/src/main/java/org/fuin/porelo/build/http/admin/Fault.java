package org.fuin.porelo.build.http.admin;

/** What a forge client names a failed call by; the forge clients each have this same set. */
public enum Fault {
    /** The credential was refused. */
    CREDENTIAL_REFUSED,
    /** The forge names no such thing. */
    NOT_FOUND,
    /** The rate limit is spent. */
    RATE_LIMITED,
    /** A write was sent and no answer came. */
    WRITE_OUTCOME_UNKNOWN,
    /** The forge refused the request. */
    REFUSED,
    /** The forge answered with nothing readable. */
    MALFORMED,
    /** The forge could not be reached. */
    UNAVAILABLE
}
