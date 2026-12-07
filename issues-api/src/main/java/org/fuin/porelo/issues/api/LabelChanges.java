package org.fuin.porelo.issues.api;

import org.jspecify.annotations.Nullable;

/**
 * The members of a label an update sets: each one given replaces the label's, each {@code null}
 * stays, and a description of {@code ""} clears it.
 *
 * @param name Its new name.
 * @param color Its new color, six hexadecimal digits without {@code #}.
 * @param description Its new description, or {@code ""} for none.
 */
public record LabelChanges(
        @Nullable String name, @Nullable String color, @Nullable String description) {}
