package org.fuin.porelo.issues.api.model;

import org.jspecify.annotations.Nullable;

/**
 * Which field holds an issue's priority, and the option of it that stands for each neutral word. A
 * value passes as it is, by the option's name, so an option that stands for no word is read as no
 * priority, and a word without an option cannot be set.
 *
 * @param field the field, which need not be one of {@link Schema#fields()}, since it may be the
 *     organization's and not the board's
 * @param highest the option for Highest, or {@code null} for none
 * @param high the option for High, or {@code null} for none
 * @param medium the option for Medium, or {@code null} for none
 * @param low the option for Low, or {@code null} for none
 * @param lowest the option for Lowest, or {@code null} for none
 */
public record Priority(
        FieldName field,
        @Nullable String highest,
        @Nullable String high,
        @Nullable String medium,
        @Nullable String low,
        @Nullable String lowest) {}
