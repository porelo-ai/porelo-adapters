package org.fuin.porelo.issues.api.model;

import org.jspecify.annotations.Nullable;

/**
 * A label of a scope's list.
 *
 * @param name its name
 * @param color six hexadecimal digits without {@code #}, or null where the tracker keeps none
 * @param description its description, or null for none
 */
public record Label(String name, @Nullable String color, @Nullable String description) {}
