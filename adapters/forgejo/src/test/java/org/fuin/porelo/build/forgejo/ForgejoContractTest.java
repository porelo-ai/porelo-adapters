package org.fuin.porelo.build.forgejo;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.contract.AdapterDescribeContract;
import org.fuin.porelo.build.contract.AdapterContract;
import org.fuin.porelo.build.contract.JavaExecutable;
import org.fuin.porelo.build.contract.ServiceValues;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * Exercises Forgejo's adapter as an installed executable through its build, review, directory and
 * administration services, its reader built on a fake Forgejo client that answers each published
 * case.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "starts the adapter by a shell script; the native check asks the program")
class ForgejoContractTest extends AdapterContract {
    /** The cases that name a pull request's address and differ in nothing else. */
    private static final Set<String> PULL_ADDRESSES =
            Set.of(
                    "close-pull-request",
                    "close-pull-request-already-closed",
                    "close-pull-request-closed-comment",
                    "close-pull-request-comment",
                    "close-pull-request-comment-lost-answer",
                    "close-pull-request-comment-posted",
                    "close-pull-request-lost-answer",
                    "close-pull-request-missing",
                    "comments-cut-off",
                    "comments-held-bidi",
                    "comments-held-zero-width",
                    "comments-lines",
                    "comments-pending",
                    "list-pull-requests",
                    "list-pull-requests-fork-gone",
                    "post-bidi",
                    "post-file",
                    "post-general",
                    "post-line",
                    "post-lost-answer",
                    "post-mention",
                    "post-other-pull-request",
                    "post-suggestion",
                    "post-zero-width",
                    "pull-request-not-approved",
                    "pull-request-of-from",
                    "pull-request-open",
                    "pull-request-opened",
                    "pull-request-opened-fork",
                    "pull-request-opened-renamed-fork",
                    "pull-request-origin",
                    "reply",
                    "reply-lost-answer",
                    "reply-outdated",
                    "reply-unknown-thread",
                    "resolve-already-resolved",
                    "resolve-lost-answer",
                    "resolve-open",
                    "resolve-unknown-complete",
                    "resolve-unknown-partial",
                    "token-error",
                    "token-refused");

    private static final ServiceValues PULLS = ServiceValues.of(Map.of("pulls", "pulls"));

    ForgejoContractTest() {
        super(ForgejoFakedAdapter.class, "forgejo");
    }

    /**
     * Reading, opening, a new thread, listing, closing and forking pull requests; neither a reply
     * nor resolving, approving or merging; every directory read but installations, which Forgejo
     * lacks; deploy keys and repository creation.
     */
    @Override
    protected AdapterDescription declared() {
        return AdapterDescription.of(
                        "forgejo",
                        List.of(
                                "https://<host>/",
                                "http://127.0.0.1:<port>/",
                                "http://[::1]:<port>/",
                                "http://localhost:<port>/"),
                        AdapterDescription.Service.of(
                                ForgeContracts.REVIEW,
                                List.of("token"),
                                "read",
                                "open",
                                "thread-open",
                                "account",
                                "sign-in",
                                "list",
                                "close",
                                "fork"),
                        AdapterDescription.Service.of(
                                ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"),
                        AdapterDescription.Service.of(
                                ForgeContracts.DIRECTORY,
                                List.of("token"),
                                "profile",
                                "keys",
                                "membership",
                                "reach",
                                "reachable",
                                "repositories",
                                "revision"),
                        AdapterDescription.Service.of(
                                ForgeContracts.ADMIN,
                                List.of("token"),
                                "deploy-keys",
                                "repository-create"))
                .withFacts(
                        new ForgeFacts(
                                List.of(
                                        ".forgejo/workflows/",
                                        ".gitea/workflows/",
                                        ".github/workflows/",
                                        ".github/actions/"),
                                List.of(),
                                new ForgeFacts.RevocationHints(
                                        Map.of(),
                                        "in the instance's settings under Applications \u2192 Authorized OAuth2 Applications"),
                                "user/settings/keys",
                                List.of(new ForgeFacts.KnownHost("codeberg.org", "Codeberg")),
                                "<login>.keys",
                                "<owner>/<repository>/settings/keys",
                                "refs/pull/<number>/head",
                                "x-access-token",
                                "Forgejo"));
    }

    @Override
    protected ServiceValues serviceValues(final String name) {
        return switch (name) {
            case "keys-signing" -> ServiceValues.NONE.outcome("unsupported");
            case "profile-without-token", "profile-refused", "keys-refused" ->
                    ServiceValues.NONE.outcome("refused");
            // Forgejo says that a repository is empty, and an empty one has no branch.
            case "reachable", "reachable-search" -> ServiceValues.NONE.outcome("absent");
            case "comments-span" -> PULLS.outcome("last-line");
            case "comments-outside-profile" -> PULLS.outcome("held");
            // Forgejo's conversion marks no thread outdated.
            case "comments-outdated" -> PULLS.outcome("unmarked");
            case "post-lines" -> PULLS.outcome("one-line");
            case "sign-in", "sign-in-no-client" ->
                    ServiceValues.of(
                                    Map.of(
                                            "authorization",
                                            "login/oauth/authorize",
                                            "scopes",
                                            "write:repository write:issue read:user read:organization"))
                            .outcome("browser");
            case "sign-in-refused" -> ServiceValues.of(Map.of("api", "api/v1"));
            case "reach", "reach-missing" ->
                    ServiceValues.of(
                            Map.of(
                                    "members", "read:organization",
                                    "administration", "write:organization",
                                    "contents", "write:repository",
                                    "workflows", "write:repository"));
            default -> PULL_ADDRESSES.contains(name) ? PULLS : ServiceValues.NONE;
        };
    }

    @Override
    protected @Nullable Object expectedBuildAnswer(final String name) {
        return ForgejoScenes.expected(name);
    }

    /**
     * Holds the describe of the adapter as it ships, by the describe mode and over the socket, to
     * {@link #declared()}, and every function it leaves out to the typed answer, through the build
     * API's describe contract.
     */
    @Test
    void theDescribeIsTheDeclaredOne() throws Exception {
        Files.createDirectories(Path.of("target"));
        final Path scratch = Files.createTempDirectory(Path.of("target"), "d-");
        try {
            AdapterDescribeContract.check(
                    JavaExecutable.write(scratch, ForgejoReader.class), declared(), scratch);
        } finally {
            try (Stream<Path> paths = Files.walk(scratch)) {
                for (final Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }
}
