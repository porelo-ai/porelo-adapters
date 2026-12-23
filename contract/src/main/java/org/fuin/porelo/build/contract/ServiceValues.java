package org.fuin.porelo.build.contract;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * What differs at an adapter's forge in one service case: the value of each placeholder the case
 * names, such as the segment of a pull request's address, and, where the contract allows more than
 * one outcome, which of them holds. Everything else is the case's own, and the suite refuses a
 * value the case does not ask for as it does one that is missing.
 *
 * @param values The values by their placeholders' names: a text, or, where the placeholder stands
 *     alone, any other value of the contract, such as a number or a list.
 * @param outcome The name of the outcome that holds, or {@code null} for a case that has one alone.
 */
public record ServiceValues(Map<String, Object> values, @Nullable String outcome) {

    /** For a case that names no placeholder and has one outcome. */
    public static final ServiceValues NONE = new ServiceValues(Map.of(), null);

    /** Copies the values. */
    public ServiceValues {
        values = Map.copyOf(values);
    }

    /**
     * Gives values to a case with one outcome.
     *
     * @param values The values by their placeholders' names.
     * @return The values, with no outcome named.
     */
    public static ServiceValues of(final Map<String, ?> values) {
        return new ServiceValues(Map.copyOf(values), null);
    }

    /**
     * Names the outcome that holds, beside the same values.
     *
     * @param name One of the outcomes the case lists.
     * @return The values with it.
     */
    public ServiceValues outcome(final String name) {
        return new ServiceValues(values, name);
    }
}
