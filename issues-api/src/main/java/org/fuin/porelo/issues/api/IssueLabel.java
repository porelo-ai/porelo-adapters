package org.fuin.porelo.issues.api;

import org.jspecify.annotations.Nullable;

/**
 * A label of a scope.
 *
 * @param name Its name.
 * @param color Six hexadecimal digits without {@code #}; {@code null} where the tracker keeps none.
 * @param description Its description; {@code null} for none.
 */
public record IssueLabel(String name, @Nullable String color, @Nullable String description) {

    /**
     * Refuses a missing name.
     *
     * @param name The name.
     * @param color The color, or {@code null}.
     * @param description The description, or {@code null}.
     */
    public IssueLabel {
        Answers.required(name, "name");
    }
}
