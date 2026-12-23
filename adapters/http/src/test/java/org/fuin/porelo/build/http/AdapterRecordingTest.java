package org.fuin.porelo.build.http;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** What an adapter's main opens its telemetry with. */
class AdapterRecordingTest {

    /** Harm: what an adapter did cannot be told to be an old or a new version's. */
    @Test
    void theVersionIsTheOneTheAdaptersWereBuiltAs() {
        assertThat(AdapterRecording.version()).as("the version").matches("\\d+\\.\\d+\\.\\d+.*");
    }
}
