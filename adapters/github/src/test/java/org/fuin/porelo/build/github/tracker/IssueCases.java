package org.fuin.porelo.build.github.tracker;

import java.net.URI;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.build.github.FakeClients;
import org.fuin.porelo.build.github.GitHubClients;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.forge.github.Batch;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.GitHubProjects;
import org.fuin.porelo.forge.github.GitHubThreads;
import org.fuin.porelo.forge.github.model.AuthorAssociation;
import org.fuin.porelo.forge.github.model.IssueComment;
import org.fuin.porelo.forge.github.model.IssueField;
import org.fuin.porelo.forge.github.model.IssueFieldOptionsInner;
import org.fuin.porelo.forge.github.model.Label;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.issues.api.view.View;

/**
 * What GitHub holds for the published cases of the issues service: project 1 of an organization
 * with issue 1 on it in the column Todo and issue 2 open off it, and what a refusal changes.
 */
public final class IssueCases {

    private static final String REPOSITORY = "fixture-org/fixture-repo";

    private IssueCases() {}

    /**
     * Sets up the fakes of an issues case, the board read into the cache the served adapter opens
     * unless the case is about a board not read yet.
     *
     * @param name The case's name.
     * @param clients The case's fakes.
     * @param token The token the case lends.
     * @return The fakes as clients that answer one request at a time.
     */
    public static GitHubClients clients(
            final String name, final FakeClients clients, final String token) {
        final TrackerScene scene =
                new TrackerScene(
                        CacheFile.directory(System::getenv),
                        Duration.ofSeconds(20),
                        FakedCase.WEB,
                        token,
                        "fixture-org",
                        clients.rest,
                        clients.projects);
        final GitHubGraphQl.ItemValue[] values = {
            TrackerScene.option("F_status", "Todo"), TrackerScene.number("F_estimate", 3)
        };
        scene.onBoard(first("Read the board"), values);
        // A write reads its item back as GitHub then holds it: with the title sent, if one was.
        clients.projects.readBackAnswers.add(
                changes ->
                        new GitHubGraphQl.Written(
                                new Batch<>(
                                        List.of(
                                                Batch.Outcome.of(
                                                        TrackerScene.item(
                                                                first(sentTitle(changes)),
                                                                values))),
                                        null,
                                        Duration.ofSeconds(1)),
                                null));
        final TrackerScene.Built off = new TrackerScene.Built(2);
        off.repository = REPOSITORY;
        off.title = "Sort the list";
        scene.offBoard(off);
        scene.quiet();
        clients.rest.labelsHeld.add(
                Models.of(
                        Label.class, "name", "bug", "color", "d73a4a", "description", "It fails"));
        clients.rest.issueComments.add(
                Models.of(
                        IssueComment.class,
                        "id",
                        7L,
                        "nodeId",
                        "IC_7",
                        "htmlUrl",
                        URI.create(FakedCase.WEB + REPOSITORY + "/issues/1#issuecomment-7"),
                        "body",
                        "Seen here too.",
                        "user",
                        Models.of(SimpleUser.class, "login", "octo", "id", 5L),
                        "authorAssociation",
                        AuthorAssociation.MEMBER,
                        "createdAt",
                        OffsetDateTime.parse("2026-12-01T10:00:00Z")));
        if (name.equals("issues-schema")) {
            clients.rest.issueFieldsHeld.add(priority());
        }
        if (!name.equals("issues-unlisted-not-loaded") && !name.equals("issues-reload-refused")) {
            scene.tracker.read(new View.WholeBoard());
        }
        if (name.endsWith("-refused")) {
            final GitHubException refused =
                    // The client's words may carry what was sent; the answer never does.
                    GitHubException.of(
                            FailureKind.CREDENTIAL_REFUSED, "Bad credentials: " + token, null);
            for (final String method : List.of("labels", "issueComments", "issues")) {
                clients.rest.failing.put(method, refused);
            }
            for (final String method :
                    List.of("look", "projectFields", "projectItems", "issueComments")) {
                clients.projects.failing.put(method, refused);
            }
        }
        return inTurn(clients);
    }

    /** The issue field GitHub gives an organization for the priority. */
    static IssueField priority() {
        final List<IssueFieldOptionsInner> options = new ArrayList<>();
        for (final String each : List.of("Urgent", "High", "Medium", "Low")) {
            options.add(
                    Models.of(
                            IssueFieldOptionsInner.class, "id", options.size() + 1L, "name", each));
        }
        return Models.of(
                IssueField.class,
                "id",
                31L,
                "nodeId",
                "IFSS_31",
                "name",
                "Priority",
                "dataType",
                IssueField.DataTypeEnum.SINGLE_SELECT,
                "options",
                options);
    }

    /** The board's one item, with the title given. */
    private static TrackerScene.Built first(final String title) {
        final TrackerScene.Built item = new TrackerScene.Built(1);
        item.repository = REPOSITORY;
        item.labels = List.of("bug");
        item.title = title;
        return item;
    }

    private static String sentTitle(final List<GitHubGraphQl.ItemChange> changes) {
        if (changes.size() == 1
                && changes.getFirst() instanceof GitHubGraphQl.ItemChange.Text text
                && text.title() != null
                && text.body() == null) {
            return text.title();
        }
        throw new IllegalStateException("The case sets a title alone, sent was " + changes);
    }

    private static GitHubClients inTurn(final FakeClients clients) {
        final Object lock = new Object();
        return new GitHubClients() {
            @Override
            public GitHub forApi(final String api) {
                return TrackerScene.locked(GitHub.class, clients.forApi(api), lock);
            }

            @Override
            public GitHub forWeb(final String web) {
                return TrackerScene.locked(GitHub.class, clients.forWeb(web), lock);
            }

            @Override
            public GitHubThreads threadsForWeb(final String web) {
                return clients.threadsForWeb(web);
            }

            @Override
            public GitHubProjects projectsForWeb(final String web) {
                return TrackerScene.locked(GitHubProjects.class, clients.projectsForWeb(web), lock);
            }
        };
    }
}
