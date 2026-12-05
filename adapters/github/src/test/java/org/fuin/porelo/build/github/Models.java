package org.fuin.porelo.build.github;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Builds the forge client's model records for a fake by naming only the fields a test cares about:
 * every other field the record requires gets a plain value, every optional one stays empty.
 */
public final class Models {

    /** The value a required address gets when a test names none. */
    static final URI SOMEWHERE = URI.create("https://forge.example/");

    private Models() {}

    /**
     * Builds a record.
     *
     * @param type The record's class.
     * @param named Pairs of a component's name and its value.
     * @param <T> The record's type.
     * @return The record.
     */
    public static <T extends Record> T of(final Class<T> type, final @Nullable Object... named) {
        if (named.length % 2 != 0) {
            throw new IllegalArgumentException("name and value pairs");
        }
        final Map<String, @Nullable Object> given = new HashMap<>();
        for (int index = 0; index < named.length; index += 2) {
            given.put(String.valueOf(named[index]), named[index + 1]);
        }
        final RecordComponent[] components = type.getRecordComponents();
        final Class<?>[] types = new Class<?>[components.length];
        final @Nullable Object[] values = new Object[components.length];
        for (int index = 0; index < components.length; index++) {
            final RecordComponent component = components[index];
            types[index] = component.getType();
            if (given.containsKey(component.getName())) {
                values[index] = given.remove(component.getName());
            } else if (component.getAnnotatedType().getAnnotations().length == 0) {
                values[index] = plain(component.getType());
            }
        }
        if (!given.isEmpty()) {
            throw new IllegalArgumentException(type.getSimpleName() + " has no " + given.keySet());
        }
        try {
            final Constructor<T> canonical = type.getDeclaredConstructor(types);
            return canonical.newInstance(values);
        } catch (InvocationTargetException ex) {
            throw new IllegalArgumentException(
                    type.getSimpleName() + ": " + ex.getCause().getMessage(), ex.getCause());
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object plain(final Class<?> type) {
        if (type == String.class || type == Object.class) return "";
        if (type == URI.class) return SOMEWHERE;
        if (type == Long.class || type == long.class) return 1L;
        if (type == Integer.class || type == int.class) return 1;
        if (type == Boolean.class || type == boolean.class) return Boolean.FALSE;
        if (type == OffsetDateTime.class)
            return OffsetDateTime.of(2026, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        if (type == Double.class || type == double.class) return 0.0;
        if (type == java.math.BigDecimal.class) return java.math.BigDecimal.ZERO;
        if (type == java.util.Set.class) return java.util.Set.of();
        if (type == java.util.UUID.class) return new java.util.UUID(0, 1);
        if (type == List.class) return List.of();
        if (type == Map.class) return Map.of();
        if (type.isEnum()) return type.getEnumConstants()[0];
        if (type.isRecord()) return of((Class) type);
        throw new IllegalArgumentException("no plain value for " + type.getName());
    }
}
