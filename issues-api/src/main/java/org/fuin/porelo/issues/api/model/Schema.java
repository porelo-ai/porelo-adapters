package org.fuin.porelo.issues.api.model;

import java.util.List;
import java.util.Set;

/**
 * What a board is made of, read once when a board is opened: everything a caller must know to write
 * commands the tracker can take.
 *
 * @param columns the board's columns in its order, by name
 * @param fields the board's fields, the column not among them
 * @param types the issue types new issues may have; empty without {@link Capability#ISSUE_TYPES}
 * @param scopes where the board's issues are kept and new ones may be made
 * @param capabilities what the tracker offers of what a tracker may lack
 * @param limits the longest texts the tracker takes
 */
public record Schema(
        List<String> columns,
        List<Field> fields,
        List<String> types,
        List<ScopeRef> scopes,
        Set<Capability> capabilities,
        Limits limits) {

    /**
     * The longest texts a tracker takes, in characters.
     *
     * @param title an issue's title
     * @param body an issue's text
     * @param comment a comment
     */
    public record Limits(int title, int body, int comment) {}

    /** Copies the lists. */
    public Schema {
        columns = List.copyOf(columns);
        fields = List.copyOf(fields);
        types = List.copyOf(types);
        scopes = List.copyOf(scopes);
        capabilities = Set.copyOf(capabilities);
    }

    /**
     * Answers whether the tracker offers a capability.
     *
     * @param capability the capability
     * @return whether it does
     */
    public boolean offers(final Capability capability) {
        return capabilities.contains(capability);
    }
}
