package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.fuin.porelo.build.github.tracker.TrackerScene.REPOSITORY;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.issues.api.Progress;
import org.fuin.porelo.issues.api.model.ChangeToken;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.view.View;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Every GitHub request of each Issues1 call, counted by the client's method, against the cache
 * design's table: a call that asks more, or asks where the design asks nothing, turns this red.
 * Only a whole read fills an empty cache (one hard refresh, logged with its cause); a filled cache
 * answers the whole board, the schema, the named issues and the unlisted ones without asking; a
 * quiet poll asks the quick check alone; a reload is one hard refresh of a single quick check.
 */
class GitHubLoadDesignTest {

    @TempDir Path copies;

    /** {@return the requests the call asked, by method, REST and GraphQL together} */
    private static Map<String, Integer> asked(final TrackerScene scene, final Runnable call) {
        final int projects = scene.projects.calls.size();
        final int rest = scene.rest.calls.size();
        call.run();
        final Map<String, Integer> counted = new TreeMap<>();
        for (final FakeGitHub.Call each :
                scene.projects.calls.subList(projects, scene.projects.calls.size())) {
            counted.merge(each.method(), 1, Integer::sum);
        }
        for (final FakeGitHub.Call each :
                List.copyOf(scene.rest.calls).subList(rest, scene.rest.calls.size())) {
            counted.merge(each.method(), 1, Integer::sum);
        }
        return counted;
    }

    private static TrackerScene board(final Path copies) {
        final TrackerScene scene = new TrackerScene(copies);
        scene.onBoard(new Built(1), TrackerScene.option("F_status", "Todo"));
        scene.onBoard(new Built(2), TrackerScene.option("F_status", "Done"));
        scene.openList(REPOSITORY);
        scene.quiet();
        return scene;
    }

    /**
     * The design's hard refresh of a board in one repository, its project's id not yet known: a
     * cache that holds nothing reads the items in the cold ranges of days, one page each.
     */
    private static final Map<String, Integer> FIRST_FILL =
            Map.of(
                    "projectFields",
                    1,
                    "look",
                    1,
                    "projectItemStamps",
                    1,
                    "projectItemValues",
                    ItemRanges.COLD,
                    "issueFields",
                    1,
                    "issues",
                    1);

    /**
     * The design's hard refresh of the same board when the cache knows the project's id: a board
     * this small is one range.
     */
    private static final Map<String, Integer> RELOAD =
            Map.of(
                    "look",
                    1,
                    "projectItemStamps",
                    1,
                    "projectItemValues",
                    1,
                    "issueFields",
                    1,
                    "issues",
                    1);

    @Test
    void theWholeBoardOnAnEmptyCacheIsOneHardRefreshAsTheDesignCountsItLoggedWithItsCause() {
        // Harm: the first read of a board asks GitHub more than the design allows and meets its
        // limits on a board of thousands of issues.
        final TrackerScene scene = board(copies);

        assertThat(asked(scene, () -> scene.tracker.read(new View.WholeBoard())))
                .as(
                        "one fields read, one quick check, the items' times and ranges, the field"
                                + " definitions, the list")
                .isEqualTo(new TreeMap<>(FIRST_FILL));
        assertThat(scene.logged)
                .as("one hard refresh, logged with its cause")
                .filteredOn(line -> line.contains("hard refresh"))
                .singleElement()
                .asString()
                .contains("because");
    }

    @Test
    void aFilledCacheAnswersTheWholeBoardTheSchemaIssuesAndUnlistedAskingNothing() {
        // Harm: a view the planner reads at every start or every click asks GitHub again.
        final TrackerScene scene = board(copies);
        scene.tracker.read(new View.WholeBoard());

        assertThat(
                        asked(
                                scene,
                                () -> {
                                    scene.tracker.read(new View.WholeBoard());
                                    scene.tracker.read(new View.BoardSchema());
                                    scene.tracker.read(
                                            new View.Issues(new IssueRef(REPOSITORY + "#1")));
                                    scene.tracker.read(new View.Unlisted());
                                }))
                .as("nothing asked")
                .isEmpty();
    }

    @Test
    void aQuietPollAsksTheQuickCheckAlone() {
        // Harm: every poll of a board nobody changed spends GitHub's limit on reads.
        final TrackerScene scene = board(copies);
        final ChangeToken token = scene.tracker.read(new View.WholeBoard()).token();

        assertThat(
                        asked(
                                scene,
                                () ->
                                        scene.tracker.read(
                                                new View.ChangedSince(token), Progress.NONE)))
                .as("one quick check")
                .isEqualTo(Map.of("look", 1));
    }

    @Test
    void aReloadIsOneHardRefreshOfASingleQuickCheckLoggedAsAsked() {
        // Harm: a person's reload asks the project's fields and the quick check twice.
        final TrackerScene scene = board(copies);
        scene.tracker.read(new View.WholeBoard());
        scene.logged.clear();

        assertThat(asked(scene, () -> scene.tracker.read(new View.Reload())))
                .as(
                        "one quick check carrying the fields, the items' times and range, the"
                                + " definitions, the list")
                .isEqualTo(new TreeMap<>(RELOAD));
        assertThat(scene.logged)
                .as("the reload logged as a hard refresh")
                .filteredOn(line -> line.contains("hard refresh"))
                .hasSize(1);
    }

    @Test
    void commentsAndLabelsAskOneRequestEachAndNeverTheBoard() {
        // Harm: an issue's comments or a repository's labels start the board's whole read.
        final TrackerScene scene = board(copies);

        assertThat(
                        asked(
                                scene,
                                () ->
                                        scene.tracker.read(
                                                new View.Comments(
                                                        new IssueRef(REPOSITORY + "#1")))))
                .as("the comments' one page")
                .isEqualTo(Map.of("issueComments", 1));
        assertThat(
                        asked(
                                scene,
                                () ->
                                        scene.tracker.read(
                                                new View.Labels(
                                                        new ScopeRef(
                                                                TrackerScene.WEB + REPOSITORY)))))
                .as("the labels' one page")
                .isEqualTo(Map.of("labels", 1));
    }
}
