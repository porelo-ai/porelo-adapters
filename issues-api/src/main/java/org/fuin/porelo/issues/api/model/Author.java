package org.fuin.porelo.issues.api.model;

/**
 * Who made an issue or a comment.
 *
 * @param name the account's name at the tracker
 * @param standing what the account is to the issue's scope
 */
public record Author(String name, Standing standing) {

    /** What an account is to a scope, the closest first. */
    public enum Standing {
        /** It owns the scope. */
        OWNER,
        /** It is a member of the scope's organization. */
        MEMBER,
        /** It was given access to the scope. */
        COLLABORATOR,
        /** It has contributed to the scope. */
        CONTRIBUTOR,
        /** None of these, or the tracker does not say. */
        NONE
    }
}
