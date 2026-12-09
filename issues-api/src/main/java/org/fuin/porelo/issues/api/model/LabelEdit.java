package org.fuin.porelo.issues.api.model;

import org.jspecify.annotations.Nullable;

/**
 * What an update sets of a label: each member given replaces the label's, each null stays.
 *
 * @param name its new name
 * @param color its new color, six hexadecimal digits without {@code #}
 * @param description its new description, or {@code ""} for none
 */
public record LabelEdit(
        @Nullable String name, @Nullable String color, @Nullable String description) {}
