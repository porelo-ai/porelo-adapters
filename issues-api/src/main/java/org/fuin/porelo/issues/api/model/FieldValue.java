package org.fuin.porelo.issues.api.model;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A board field's value, of the field's own {@link Field.Kind kind}. */
public sealed interface FieldValue {

    /**
     * Free text.
     *
     * @param value the text
     */
    record Text(String value) implements FieldValue {}

    /**
     * A number.
     *
     * @param value the number
     */
    record Number(BigDecimal value) implements FieldValue {}

    /**
     * One of a select's options.
     *
     * @param name the option's name, as the board shows it
     */
    record Option(String name) implements FieldValue {}

    /**
     * A day.
     *
     * @param value the day
     */
    record Date(LocalDate value) implements FieldValue {}

    /**
     * An iteration.
     *
     * @param title the iteration's title
     */
    record Iteration(String title) implements FieldValue {}
}
