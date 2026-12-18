package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.issues.IssueFixtures.PROJECT_ID;
import static org.fuin.porelo.build.github.issues.IssueFixtures.UPDATED;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.forge.github.Exchange;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.wire.LimitFactors;
import org.junit.jupiter.api.Test;

class SideBySideChangesTest {

    private final IssueFixtures.Scene scene = new IssueFixtures.Scene();

    private final Pace pace =
            new Pace(Clock.fixed(UPDATED, ZoneOffset.UTC), LimitFactors.DEFAULT, wait -> {});

    private static GitHubGraphQl.ItemChange value(final int item) {
        return new GitHubGraphQl.ItemChange.Value(
                GitHubGraphQl.FieldValue.option("ITEM_" + item, "F_status", "O_done"));
    }

    @Test
    void anIssuesChangesStayInOneMutationInTheirOrder() {
        // Harm: an issue's changes split over mutations sent side by side may land out of order,
        // a comment before the text it speaks of or a value before its item exists.
        final List<String> issues = new ArrayList<>();
        final List<GitHubGraphQl.ItemChange> changes = new ArrayList<>();
        for (int item = 1; item <= 6; item++) {
            issues.add("I_" + item);
            changes.add(value(item));
        }
        issues.add("I_1");
        changes.add(new GitHubGraphQl.ItemChange.Text("I_1", "T", null));
        issues.add("I_1");
        changes.add(new GitHubGraphQl.ItemChange.Comment("I_1", "marker"));

        final List<SideBySideChanges.Sent> sent =
                SideBySideChanges.send(scene.call, pace, PROJECT_ID, issues, changes, true);

        assertThat(sent)
                .as("every change saved, one answer each, in the order given")
                .hasSize(8)
                .allSatisfy(one -> assertThat(one.outcome().saved()).as("saved").isTrue());
        assertThat(scene.projects.calls("changeIssues"))
                .as("I_1's three changes together and in order, the others packed beside them")
                .extracting(called -> called.arguments().get(1))
                .containsExactly(
                        List.of(
                                value(1),
                                new GitHubGraphQl.ItemChange.Text("I_1", "T", null),
                                new GitHubGraphQl.ItemChange.Comment("I_1", "marker"),
                                value(2),
                                value(3),
                                value(4),
                                value(5),
                                value(6)));
    }

    @Test
    void everyRequestSentSideBySideIsCountedOnTheCallsMeter() {
        // Harm: requests sent on worker threads that the call's line does not count hide what a
        // write cost, so a slow or costly write looks cheap.
        final IssueCall heard =
                new IssueCall(
                        IssueFixtures.WEB,
                        IssueFixtures.TOKEN,
                        scene.rest,
                        (GitHubProjects)
                                Proxy.newProxyInstance(
                                        GitHubProjects.class.getClassLoader(),
                                        new Class<?>[] {GitHubProjects.class},
                                        (proxy, method, args) -> {
                                            if (method.getName().equals("within")) {
                                                return proxy;
                                            }
                                            synchronized (scene.projects) {
                                                if (method.getName().equals("changeIssues")) {
                                                    CallMeter.heard(
                                                            new Exchange(
                                                                    "POST",
                                                                    "/graphql",
                                                                    200,
                                                                    100,
                                                                    Duration.ZERO));
                                                }
                                                try {
                                                    return method.invoke(scene.projects, args);
                                                } catch (final InvocationTargetException e) {
                                                    throw e.getCause();
                                                }
                                            }
                                        }),
                        scene.call.deadline());
        final List<String> issues = new ArrayList<>();
        final List<GitHubGraphQl.ItemChange> changes = new ArrayList<>();
        for (int item = 1; item <= 40; item++) {
            issues.add("I_" + item);
            changes.add(value(item));
        }

        SideBySideChanges.send(heard, pace, PROJECT_ID, issues, changes, false);

        assertThat(heard.meter().requests()).as("the five mutations counted").isEqualTo(5);
        assertThat(heard.meter().bytes())
                .as("the bytes of all five answers, read on the workers' threads")
                .isEqualTo(500L);
    }

    @Test
    void aRateLimitStopsThePartsNotYetSent() {
        // Harm: parts sent on into a rate limit are refused one after another and keep GitHub's
        // limit spent; answered as refused, the planner would not send them again after the wait.
        scene.projects.failing.put(
                "changeIssues",
                GitHubException.of(FailureKind.RATE_LIMITED, "API rate limit exceeded", null));
        final List<String> issues = new ArrayList<>();
        final List<GitHubGraphQl.ItemChange> changes = new ArrayList<>();
        for (int item = 1; item <= 40; item++) {
            issues.add("I_" + item);
            changes.add(value(item));
        }

        final List<SideBySideChanges.Sent> sent =
                SideBySideChanges.send(scene.call, pace, PROJECT_ID, issues, changes, false);

        assertThat(scene.projects.calls("changeIssues"))
                .as("at most the four parts in flight were sent")
                .hasSizeLessThanOrEqualTo(4);
        assertThat(sent.subList(32, 40))
                .as("the fifth part, begun only after a part met the limit, is not sent")
                .allSatisfy(
                        one ->
                                assertThat(one.outcome() != null && one.outcome().isNotSent())
                                        .as("not sent")
                                        .isTrue());
    }
}
