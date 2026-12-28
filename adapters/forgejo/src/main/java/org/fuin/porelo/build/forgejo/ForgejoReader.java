package org.fuin.porelo.build.forgejo;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.Build;
import org.fuin.porelo.build.api.BuildAdapter;
import org.fuin.porelo.build.api.BuildMain;
import org.fuin.porelo.build.api.BuildReader;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.build.api.ForkedRepository;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.PullRequest;
import org.fuin.porelo.build.api.PullRequestPage;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewReader;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.api.Target;
import org.fuin.porelo.build.forgejo.admin.ForgejoAdmin;
import org.fuin.porelo.build.forgejo.directory.ForgejoDirectory;
import org.fuin.porelo.build.forgejo.review.ForgejoInstance;
import org.fuin.porelo.build.forgejo.review.ForgejoPullRequests;
import org.fuin.porelo.build.forgejo.review.ForgejoReviewReader;
import org.fuin.porelo.build.http.AdapterRecording;
import org.fuin.porelo.build.http.FailureLog;
import org.fuin.porelo.build.http.ReadsAgain;
import org.fuin.porelo.build.http.Transport;
import org.fuin.porelo.build.http.admin.AdminServing;
import org.fuin.porelo.build.http.admin.ForgeAdmin;
import org.fuin.porelo.build.http.directory.DirectoryServing;
import org.fuin.porelo.build.http.directory.ForgeDirectory;
import org.fuin.porelo.build.review.PullRequestCalls;
import org.fuin.porelo.build.review.PullRequestsServing;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoClient;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.http.Http;
import org.fuin.porelo.forge.http.Retry;
import org.fuin.porelo.telemetry.Telemetry;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ForgeFacts;
import org.jspecify.annotations.Nullable;

/**
 * Reads Forgejo Actions through the Forgejo client of the instance Porelo names; it asks nothing of
 * Forgejo itself and judges every failure by the client's kind alone.
 */
public final class ForgejoReader
        implements BuildReader, PullRequestsServing, DirectoryServing, AdminServing {

    /**
     * Where its instances host git: any host over https, and a host's own Forgejo over http on the
     * loopback interface at any port, the only place a token travels over http.
     */
    static final List<String> GIT_ADDRESSES =
            Stream.concat(
                            Stream.of("https://<host>/"),
                            ForgejoInstance.LOOPBACK.stream()
                                    .map(host -> "http://" + host + ":<port>/"))
                    .toList();

    /** What this adapter serves. */
    static final AdapterDescription DESCRIPTION =
            AdapterDescription.of(
                            "forgejo",
                            GIT_ADDRESSES,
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
                                    ForgeContracts.BUILD,
                                    List.of("token"),
                                    "read-status",
                                    "read-log"),
                            // Forgejo has no installations: "installation" is left out. It lists no
                            // signing keys, which "keys" answers per call as
                            // NotSupported("keys:signing"). It publishes no host keys: "host-keys"
                            // is left out.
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

    /**
     * How long one call of Porelo's, all of its requests together, may take, before {@code
     * limits.services}; Porelo's own bound on a call lies above it, so this answer arrives first.
     */
    public static final Duration CALL = Duration.ofSeconds(300);

    /** Makes the Forgejo clients of the instances Porelo names. */
    public interface Clients {

        /**
         * Returns the client of the instance whose API a build call names.
         *
         * @param api The API address, {@code <root>api/v1}.
         * @return Its client.
         * @throws IllegalArgumentException When the address is no Forgejo API.
         */
        Forgejo api(String api);

        /**
         * Returns the client of the instance whose web address a review call names.
         *
         * @param web The instance's web address, {@code <root>}.
         * @return Its client.
         * @throws IllegalArgumentException When the address is no instance's.
         */
        Forgejo web(String web);

        /**
         * Returns the clients that reach Forgejo over the network through one transport.
         *
         * @param limits The time factors, whose {@code services} scales the connect bound and whose
         *     {@code retries} the waits before a read is sent again.
         * @param telemetry Told of each request, and of each failed try of a read.
         * @return They.
         */
        static Clients overNetwork(final LimitFactors limits, final Telemetry telemetry) {
            final Http http = new Http(Transport.trusting(limits), telemetry.observer());
            final Retry again =
                    ReadsAgain.of(limits, telemetry, "Forgejo", Clients::kind, failed -> {});
            return new Clients() {
                @Override
                public Forgejo api(final String api) {
                    return ForgejoClient.forApi(URI.create(api), http)
                            .withRetry(again)
                            .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
                }

                @Override
                public Forgejo web(final String web) {
                    return ForgejoClient.forWeb(URI.create(web), http)
                            .withRetry(again)
                            .withMostAnswerBytes(Transport.MOST_ANSWER_BYTES);
                }
            };
        }

        private static String kind(final Exception failure) {
            return failure instanceof ForgejoException e
                    ? e.kind() + ", status " + e.status()
                    : failure.getClass().getName();
        }
    }

    private final Function<LimitFactors, Clients> made;
    private final Clock clock;
    private final Telemetry telemetry;
    private final FailureLog failures;

    private final ForgejoBuilds builds;

    private final ReviewReader review;

    private final ForgejoPullRequests pullRequests;

    private final ForgejoDirectory directory;

    private final ForgejoAdmin admin;

    /**
     * Creates a reader.
     *
     * @param clients Makes the clients, their connects bounded by the factors given.
     * @param clock What a call is timed by.
     * @param limits The time factors, whose {@code services} scales each deadline.
     */
    public ForgejoReader(
            final Function<LimitFactors, Clients> clients,
            final Clock clock,
            final LimitFactors limits) {
        this(clients, clock, limits, Telemetry.off());
    }

    /**
     * Creates a reader.
     *
     * @param clients Makes the clients, their connects bounded by the factors given.
     * @param clock What a call is timed by.
     * @param limits The time factors, whose {@code services} scales each deadline.
     * @param telemetry What a failed review call is logged with.
     */
    ForgejoReader(
            final Function<LimitFactors, Clients> clients,
            final Clock clock,
            final LimitFactors limits,
            final Telemetry telemetry) {
        this.made = clients;
        this.clock = clock;
        this.telemetry = telemetry;
        this.failures = new FailureLog(telemetry);
        final Duration call = limits.services(CALL);
        final Clients instances = clients.apply(limits);
        this.builds = new ForgejoBuilds(instances, clock, call);
        this.review = new ForgejoReviewReader(instances::web, call, clock);
        this.pullRequests = new ForgejoPullRequests(instances::web, call, clock);
        this.directory = new ForgejoDirectory(instances::web, call, clock);
        this.admin = new ForgejoAdmin(instances::web, call, clock);
    }

    /**
     * Returns the forge-side pull request calls; a caller outside the dispatch skips the refusal
     * mapping.
     */
    @Override
    public PullRequestCalls pullRequestCalls() {
        return pullRequests;
    }

    /**
     * Returns the forge-side directory reads; a caller outside the dispatch skips the refusal
     * mapping.
     */
    @Override
    public ForgeDirectory forgeDirectory() {
        return directory;
    }

    /** Returns the log a failed directory, administration or review call is written to. */
    @Override
    public FailureLog failures() {
        return failures;
    }

    /**
     * Returns the forge-side administration calls; a caller outside the dispatch skips the refusal
     * mapping.
     */
    @Override
    public ForgeAdmin forgeAdmin() {
        return admin;
    }

    /** Returns this reader with the deadlines Porelo's limits line scales. */
    @Override
    public ForgejoReader withLimits(final LimitFactors limits) {
        return new ForgejoReader(made, clock, limits, telemetry);
    }

    /**
     * Runs the build protocol server.
     *
     * @param arguments The build executable's command and socket path.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(
                AdapterRecording.of("porelo-adapter-forgejo"),
                (telemetry, limits) ->
                        new BuildAdapter(
                                new ForgejoReader(
                                        factors -> Clients.overNetwork(factors, telemetry),
                                        Clock.systemUTC(),
                                        limits,
                                        telemetry),
                                List.of()),
                arguments);
    }

    /** Returns a pull request's facts, as {@link ForgejoReviewReader} reads them. */
    @Override
    public ReviewFacts pullRequest(final ForgeAccess access, final String url) {
        return failures.answering(
                "PullRequest", access.token(), () -> review.pullRequest(access, url));
    }

    /** Returns the account the lent token stands for, as {@link ForgejoReviewReader} reads it. */
    @Override
    public ReviewAccount account(final ForgeAccess access) {
        return failures.answering("Account", access.token(), () -> review.account(access));
    }

    /** Describes how the instance grants a token to a person's sign-in; asks Forgejo nothing. */
    @Override
    public SignInGrant signIn(final String api, final @Nullable String clientId) {
        return failures.answering("SignIn", null, () -> review.signIn(api, clientId));
    }

    /** Returns the open pull request from a branch of upstream or of a fork, opening none. */
    @Override
    public @Nullable FoundPullRequest pullRequestOf(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String from) {
        return failures.answering(
                "PullRequestOf",
                access.token(),
                () -> review.pullRequestOf(access, upstream, branch, from));
    }

    /** Returns one page of a pull request's conversation. */
    @Override
    public ConversationPage comments(
            final ForgeAccess access, final String url, final @Nullable String cursor) {
        return failures.answering(
                "Comments", access.token(), () -> review.comments(access, url, cursor));
    }

    /** Opens the branch's pull request, or answers the open one, as {@link ForgejoReviewReader}. */
    @Override
    public PullRequest open(
            final ForgeAccess access,
            final String upstream,
            final String branch,
            final @Nullable String title,
            final @Nullable String from,
            final @Nullable String body) {
        return failures.answering(
                "OpenPullRequest",
                access.token(),
                () -> review.open(access, upstream, branch, title, from, body));
    }

    /** Writes one released result, once. */
    @Override
    public String post(
            final ForgeAccess access,
            final String url,
            final String document,
            final boolean opens) {
        return failures.answering(
                "Post", access.token(), () -> review.post(access, url, document, opens));
    }

    /** Returns one page of a repository's pull requests. */
    @Override
    public PullRequestPage pullRequests(
            final ForgeAccess access,
            final String upstream,
            final ReviewFacts.State state,
            final @Nullable String author,
            final @Nullable String cursor) {
        return failures.answering(
                "PullRequests",
                access.token(),
                () ->
                        PullRequestsServing.super.pullRequests(
                                access, upstream, state, author, cursor));
    }

    /** Closes a pull request, with a comment when one is given. */
    @Override
    public void close(final ForgeAccess access, final String url, final @Nullable String comment) {
        failures.answering(
                "Close",
                access.token(),
                () -> {
                    PullRequestsServing.super.close(access, url, comment);
                    return url;
                });
    }

    /** Forks a repository into the account the token stands for, or answers its fork. */
    @Override
    public ForkedRepository fork(final ForgeAccess access, final String upstream) {
        return failures.answering(
                "Fork", access.token(), () -> PullRequestsServing.super.fork(access, upstream));
    }

    /** Returns what this adapter serves. */
    @Override
    public AdapterDescription describe() {
        return DESCRIPTION;
    }

    /** Returns the head commit of the named branch, or an empty string when absent. */
    @Override
    public String head(final Target target, final String branch) {
        return builds.head(target, branch);
    }

    /** Reads the commit's aggregate verdict, bounded run and job lists, and requested log tails. */
    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        return builds.build(target, commit, logs);
    }
}
