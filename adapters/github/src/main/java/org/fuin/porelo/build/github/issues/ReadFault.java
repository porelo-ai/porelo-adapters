package org.fuin.porelo.build.github.issues;

import java.util.ServiceLoader;
import org.jspecify.annotations.Nullable;

/**
 * A fault a test build puts into the adapter's requests to GitHub, so a test sees the adapter meet
 * a limit without spending a real one. The shipped build provides none, and then nothing happens.
 */
public interface ReadFault {

    /** Told when a write was answered. */
    void written();

    /** Throws the fault when it is due before a read; returns otherwise. */
    void before();

    /** The fault a test build provides, or null. */
    final class Provided {

        private static final @Nullable ReadFault FAULT =
                ServiceLoader.load(ReadFault.class, ReadFault.class.getClassLoader())
                        .findFirst()
                        .orElse(null);

        private Provided() {}

        /** Tells the provided fault a write was answered, if a test build provides one. */
        static void written() {
            final @Nullable ReadFault fault = FAULT;
            if (fault != null) {
                fault.written();
            }
        }

        /** Lets the provided fault act before a read, if a test build provides one. */
        static void before() {
            final @Nullable ReadFault fault = FAULT;
            if (fault != null) {
                fault.before();
            }
        }
    }
}
