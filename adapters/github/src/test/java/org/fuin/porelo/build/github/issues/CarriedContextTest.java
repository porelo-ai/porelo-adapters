package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.issues.IssueFixtures.PROJECT_ID;
import static org.fuin.porelo.build.github.issues.IssueFixtures.UPDATED;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.telemetry.Span;
import org.fuin.porelo.telemetry.TelemetryInMemory;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

/**
 * The context of a call comes along to every thread the adapter starts for it. Harm: a request made
 * side by side stands in no trace, or in that of another call.
 */
class CarriedContextTest {

    private final TelemetryInMemory telemetry =
            TelemetryInMemory.service("test", "1", Map.of(), System.err);

    private final IssueFixtures.Scene scene = new IssueFixtures.Scene();

    private final Pace pace =
            new Pace(
                    Clock.fixed(UPDATED, ZoneOffset.UTC),
                    LimitFactors.DEFAULT,
                    wait -> {},
                    telemetry);

    /** The contexts the work ran in, none where a thread had none. */
    private final List<String> seen = Collections.synchronizedList(new ArrayList<>());

    private void saw() {
        seen.add(String.valueOf(telemetry.current().trace()));
    }

    /** Runs a call in a span of its own; {@return the trace its threads should see} */
    private String within(final Runnable call) {
        try (Span span = telemetry.span("call").start()) {
            call.run();
            return String.valueOf(span.trace());
        }
    }

    @Test
    void theTasksOfARunSeeTheirOwnCallsContext() {
        final ParallelReads reads = new ParallelReads(pace);
        for (int time = 1; time <= 2; time++) {
            seen.clear();
            final String context =
                    within(
                            () ->
                                    reads.run(
                                            scene.call,
                                            Collections.nCopies(8, this::saw),
                                            scene.call.deadline()));
            assertThat(seen).as("the tasks of call %s", context).hasSize(8).containsOnly(context);
        }
    }

    @Test
    void aReadOfALaneAndOneItQueuesSeeTheCallsContext() {
        final String context =
                within(
                        () -> {
                            try (ParallelReads.Lanes lanes =
                                    new ParallelReads(pace)
                                            .open(scene.call, scene.call.deadline())) {
                                lanes.add(
                                        () -> {
                                            saw();
                                            lanes.addGraphQl(this::saw);
                                        });
                                lanes.finish();
                            }
                        });

        assertThat(seen).as("the read and the one it queued").containsExactly(context, context);
    }

    @Test
    void changesSentSideBySideSeeTheCallsContext() {
        final GitHubProjects listening =
                (GitHubProjects)
                        Proxy.newProxyInstance(
                                GitHubProjects.class.getClassLoader(),
                                new Class<?>[] {GitHubProjects.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("within")) {
                                        return proxy;
                                    }
                                    if (method.getName().equals("changeIssues")) {
                                        saw();
                                    }
                                    synchronized (scene.projects) {
                                        try {
                                            return method.invoke(scene.projects, args);
                                        } catch (final InvocationTargetException e) {
                                            throw e.getCause();
                                        }
                                    }
                                });
        final IssueCall call =
                new IssueCall(
                        IssueFixtures.WEB,
                        IssueFixtures.TOKEN,
                        scene.rest,
                        listening,
                        scene.call.deadline());
        final List<String> issues = new ArrayList<>();
        final List<GitHubGraphQl.ItemChange> changes = new ArrayList<>();
        for (int item = 1; item <= 40; item++) {
            issues.add("I_" + item);
            changes.add(
                    new GitHubGraphQl.ItemChange.Value(
                            GitHubGraphQl.FieldValue.option("ITEM_" + item, "F_status", "O_done")));
        }

        final String context =
                within(
                        () ->
                                SideBySideChanges.send(
                                        call, pace, PROJECT_ID, issues, changes, false));

        assertThat(seen).as("the five mutations").hasSize(5).containsOnly(context);
    }
}
