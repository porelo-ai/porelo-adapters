package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ServiceLoader;
import org.junit.jupiter.api.Test;

/** The shipped build provides no fault before GitHub's reads. */
class ReadFaultTest {

    @Test
    void theShippedBuildProvidesNoFault() {
        // Harm: a test build's fault answering the rate limit to a real user.
        assertThat(ServiceLoader.load(ReadFault.class, ReadFault.class.getClassLoader()).stream())
                .as("no fault on the shipped build's class path")
                .isEmpty();
    }
}
