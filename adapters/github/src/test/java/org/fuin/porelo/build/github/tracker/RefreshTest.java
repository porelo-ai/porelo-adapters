package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.FakeGitHubProjects;
import org.fuin.porelo.build.github.issues.CallMeter;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.References;
import org.fuin.porelo.forge.github.Exchange;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/** What the record of a refresh counts. */
class RefreshTest {

    private static final String WEB = "https://github.com/";

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service("test", "1", Map.of(), System.err);

    private final Pace pace =
            new Pace(Clock.systemUTC(), LimitFactors.DEFAULT, wait -> {}, telemetry);

    /** Harm: one refresh is blamed for what another one, or the rest of the call, cost. */
    @Test
    void twoRefreshesInOneCallDoNotCountEachOthersRequests() {
        final FakeGitHub rest = new FakeGitHub(WEB);
        final IssueCall call =
                new IssueCall(WEB, "token", rest, new FakeGitHubProjects(rest.guard), Instant.MAX);

        refresh(call, 2);
        asked(call, 1);
        refresh(call, 3);

        assertThat(telemetry.spans())
                .as("requests and bytes of each refresh")
                .extracting(
                        each -> each.attributes().get("porelo.cache.requests"),
                        each -> each.attributes().get("porelo.cache.bytes"))
                .containsExactly(tuple(2L, 200L), tuple(3L, 300L));
    }

    private void refresh(final IssueCall call, final int requests) {
        Refresh.SOFT.recorded(
                call,
                pace,
                new References.Project("acme", false, 1),
                CacheTest.filled(new CacheTest.Clock()),
                () -> asked(call, requests));
    }

    /** Sends requests of a call, each answered with a hundred bytes. */
    private int asked(final IssueCall call, final int requests) {
        for (int each = 0; each < requests; each++) {
            pace.read(
                    call,
                    () -> {
                        CallMeter.heard(new Exchange("GET", "/", 200, 100, Duration.ZERO));
                        return "answered";
                    });
        }
        return requests;
    }
}
