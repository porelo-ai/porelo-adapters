package org.fuin.porelo.build.forgejo;

import java.lang.reflect.Constructor;
import java.lang.reflect.RecordComponent;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.JobLog;
import org.fuin.porelo.forge.forgejo.Page;
import org.fuin.porelo.forge.forgejo.model.ActionRun;
import org.fuin.porelo.forge.forgejo.model.ActionRunJob;
import org.fuin.porelo.forge.forgejo.model.Branch;
import org.fuin.porelo.forge.forgejo.model.Comment;
import org.fuin.porelo.forge.forgejo.model.Commit;
import org.fuin.porelo.forge.forgejo.model.CreateForkOption;
import org.fuin.porelo.forge.forgejo.model.CreateIssueCommentOption;
import org.fuin.porelo.forge.forgejo.model.CreateKeyOption;
import org.fuin.porelo.forge.forgejo.model.CreatePullRequestOption;
import org.fuin.porelo.forge.forgejo.model.CreatePullReviewComment;
import org.fuin.porelo.forge.forgejo.model.CreatePullReviewOptions;
import org.fuin.porelo.forge.forgejo.model.CreateRepoOption;
import org.fuin.porelo.forge.forgejo.model.DeployKey;
import org.fuin.porelo.forge.forgejo.model.Organization;
import org.fuin.porelo.forge.forgejo.model.OrganizationPermissions;
import org.fuin.porelo.forge.forgejo.model.PRBranchInfo;
import org.fuin.porelo.forge.forgejo.model.PayloadCommit;
import org.fuin.porelo.forge.forgejo.model.PublicKey;
import org.fuin.porelo.forge.forgejo.model.PullRequest;
import org.fuin.porelo.forge.forgejo.model.PullReview;
import org.fuin.porelo.forge.forgejo.model.PullReviewComment;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.fuin.porelo.forge.forgejo.model.ServerVersion;
import org.fuin.porelo.forge.forgejo.model.User;
import org.jspecify.annotations.Nullable;

/**
 * A hand-written Forgejo client: it answers what its script holds and records each call it is asked
 * - what, with which token, for which repository and ids, and under which deadline. It knows
 * nothing of Forgejo's wire format. An unscripted call fails the test.
 */
public final class FakeForgejo implements Forgejo {

    /**
     * One call asked of the fake.
     *
     * @param what The interface method.
     * @param token The token it carried.
     * @param owner The repository's owner, or "".
     * @param repo The repository's name, or "".
     * @param detail Its other arguments, as text.
     * @param deadline The deadline the client was given, or {@code null}.
     */
    public record Call(
            String what,
            String token,
            String owner,
            String repo,
            String detail,
            @Nullable Instant deadline) {}

    /**
     * A failure the fake throws when asked, made at that moment, its message carrying the token of
     * the call so an adapter that passed it on would show it.
     *
     * @param kind What it means.
     * @param delay A rate limit's wait, or {@code null} for the client's own.
     */
    public record Failure(FailureKind kind, @Nullable Duration delay) {

        /** A failure of a kind, with no wait of its own. */
        public Failure(final FailureKind kind) {
            this(kind, null);
        }
    }

    /** What every view of one fake shares: its script and the calls asked of it. */
    private static final class Script {
        private final List<Call> calls = new ArrayList<>();
        private final List<String> addresses = new ArrayList<>();
        private @Nullable String token;
        private boolean pinFirst;
        private @Nullable String repositoryName;
        private final Map<String, String> expected = new HashMap<>();
        private final Map<String, Object> branches = new HashMap<>();
        private @Nullable Object repository;
        private @Nullable Object user;
        private @Nullable Object version;
        private final Map<String, Object> repositories = new HashMap<>();
        private @Nullable Object forked;
        private @Nullable Object closed;
        private final List<CreatePullRequestOption> createdOptions = new ArrayList<>();
        private @Nullable Object issueComments;
        private @Nullable Object postedComment;
        private final Map<String, Object> runs = new HashMap<>();
        private final Map<Long, Object> jobs = new HashMap<>();
        private final Map<Long, Object> logs = new HashMap<>();
        private @Nullable Object pulls;
        private boolean pullsCounted = true;
        private boolean pullsEndless;
        private @Nullable Long pullsRepeatedTotal;
        private final Map<Long, Object> pull = new HashMap<>();
        private final Deque<Object> created = new ArrayDeque<>();
        private @Nullable Object reviews;
        private final Map<Long, Object> reviewComments = new HashMap<>();
        private final Deque<Object> createdReviews = new ArrayDeque<>();
        private IntFunction<Object> deployKeys = page -> new Page<DeployKey>(List.of(), false);
        private @Nullable Object addedKey;
        private @Nullable Object deletedKey;
        private @Nullable Object createdRepository;
        private @Nullable Object repositoryAfterCreate;
        private final Map<String, Object> keyed = new HashMap<>();
        private final List<Integer> mostAnswerBytes = new ArrayList<>();
    }

    private final URI web;
    private final Script script;
    private final @Nullable Instant deadline;

    /**
     * Creates a fake of an instance.
     *
     * @param web The instance's web root, ending in a slash.
     */
    public FakeForgejo(final String web) {
        this(URI.create(web), new Script(), null);
    }

    private FakeForgejo(final URI web, final Script script, final @Nullable Instant deadline) {
        this.web = web;
        this.script = script;
        this.deadline = deadline;
    }

    // --- the script ---

    /**
     * Makes every call carry this token; one with another fails.
     *
     * @param token The token.
     * @return This fake.
     */
    public FakeForgejo token(final String token) {
        script.token = token;
        return this;
    }

    /**
     * Makes every call carry the token the first call carried.
     *
     * @return This fake.
     */
    public FakeForgejo tokenOfFirstCall() {
        script.pinFirst = true;
        return this;
    }

    /**
     * Makes every call that names a repository name this one; one naming another fails.
     *
     * @param fullName The repository, {@code owner/name}.
     * @return This fake.
     */
    public FakeForgejo only(final String fullName) {
        script.repositoryName = fullName;
        return this;
    }

    /**
     * Makes every call of a method ask exactly this; one asking otherwise fails.
     *
     * @param what The interface method.
     * @param detail What {@link #asked()} shows after its name.
     * @return This fake.
     */
    public FakeForgejo expect(final String what, final String detail) {
        script.expected.put(what, detail);
        return this;
    }

    /** Answers a branch: a {@link Branch} or a {@link Failure}. */
    public FakeForgejo branch(final String name, final Object answer) {
        script.branches.put(name, answer);
        return this;
    }

    /** Answers the repository: a {@link Repository} or a {@link Failure}. */
    public FakeForgejo repository(final Object answer) {
        script.repository = answer;
        return this;
    }

    /** Answers the repository of a full name, before the one answer of every repository. */
    public FakeForgejo repository(final String fullName, final Object answer) {
        script.repositories.put(fullName, answer);
        return this;
    }

    /**
     * Answers the forks of every repository: a list of {@link Repository}, paged as Forgejo pages
     * it, or a {@link Failure}.
     */
    public FakeForgejo forks(final Object answer) {
        script.keyed.put("forks", answer);
        return this;
    }

    /** The most bytes of a successful answer each client was given, in the order asked. */
    public List<Integer> mostAnswerBytes() {
        return List.copyOf(script.mostAnswerBytes);
    }

    /** Answers the next fork: a {@link Repository} or a {@link Failure}. */
    public FakeForgejo forked(final Object answer) {
        script.forked = answer;
        return this;
    }

    /** Answers a close of a pull request: a {@link PullRequest} or a {@link Failure}. */
    public FakeForgejo closed(final Object answer) {
        script.closed = answer;
        return this;
    }

    /** The options of every pull request created, in order. */
    public List<CreatePullRequestOption> createdOptions() {
        return List.copyOf(script.createdOptions);
    }

    /** Answers a read of the comments on a pull request: a list of {@link Comment} or a failure. */
    public FakeForgejo issueComments(final Object answer) {
        script.issueComments = answer;
        return this;
    }

    /** Answers the posting of a comment: a {@link Comment} or a {@link Failure}. */
    public FakeForgejo commentPosted(final Object answer) {
        script.postedComment = answer;
        return this;
    }

    /**
     * Answers a directory read by its key: {@code profile:<login>} a {@link User}, {@code
     * keys:<login>} a list of {@code PublicKey}, {@code permissions} an {@code
     * OrganizationPermissions}, {@code organization} an {@code Organization}, {@code repositories}
     * a list of {@link Repository} (or a {@link Page} answered for every page, as for {@code
     * keys:<login>}), {@code commits:<owner>/<repo>} a list of {@code Commit}; each may be a {@link
     * Failure} or an exception instead.
     */
    public FakeForgejo answer(final String key, final Object answer) {
        script.keyed.put(key, answer);
        return this;
    }

    /** Answers the account: a {@link User} or a {@link Failure}. */
    public FakeForgejo user(final Object answer) {
        script.user = answer;
        return this;
    }

    /** Answers a commit's runs: a list of {@link ActionRun} or a {@link Failure}. */
    public FakeForgejo runs(final String sha, final Object answer) {
        script.runs.put(sha, answer);
        return this;
    }

    /** Answers a run's jobs: a list of {@link ActionRunJob} or a {@link Failure}. */
    public FakeForgejo jobs(final long run, final Object answer) {
        script.jobs.put(run, answer);
        return this;
    }

    /** Answers a job's log: its whole text or a {@link Failure}. */
    public FakeForgejo log(final long job, final Object answer) {
        script.logs.put(job, answer);
        return this;
    }

    /** Answers the open pull requests: a list of {@link PullRequest} or a {@link Failure}. */
    public FakeForgejo pulls(final Object answer) {
        script.pulls = answer;
        return this;
    }

    /** Lists the pull requests without their count. */
    public FakeForgejo pullsUncounted() {
        script.pullsCounted = false;
        return this;
    }

    /**
     * Answers the first page of pull requests for every page asked, counting {@code total} and
     * saying a further page follows, as a forge that repeats a page would.
     */
    public FakeForgejo pullsRepeated(final long total) {
        script.pullsRepeatedTotal = total;
        return this;
    }

    /** Says a further page of pull requests follows, whatever was read. */
    public FakeForgejo pullsEndless() {
        script.pullsEndless = true;
        return this;
    }

    /** Answers a pull request: a {@link PullRequest} or a {@link Failure}. */
    public FakeForgejo pull(final long number, final Object answer) {
        script.pull.put(number, answer);
        return this;
    }

    /** Answers the next create of a pull request: a {@link PullRequest} or a {@link Failure}. */
    public FakeForgejo created(final Object answer) {
        script.created.add(answer);
        return this;
    }

    /** Answers the server's version: a {@link ServerVersion} or a {@link Failure}. */
    public FakeForgejo version(final Object answer) {
        script.version = answer;
        return this;
    }

    /** Answers a pull request's reviews: a list of {@link PullReview} or a {@link Failure}. */
    public FakeForgejo reviews(final Object answer) {
        script.reviews = answer;
        return this;
    }

    /** Answers a review's comments: a list of {@link PullReviewComment} or a {@link Failure}. */
    public FakeForgejo reviewComments(final long review, final Object answer) {
        script.reviewComments.put(review, answer);
        return this;
    }

    /** Answers the next create of a review: a {@link PullReview} or a {@link Failure}. */
    public FakeForgejo createdReview(final Object answer) {
        script.createdReviews.add(answer);
        return this;
    }

    /**
     * Answers each page of a repository's deploy keys: a {@link Page} of {@link DeployKey} or a
     * {@link Failure}.
     */
    public FakeForgejo deployKeyPages(final IntFunction<Object> pages) {
        script.deployKeys = pages;
        return this;
    }

    /** Answers the add of a deploy key: a {@link DeployKey} or a {@link Failure}. */
    public FakeForgejo addedKey(final Object answer) {
        script.addedKey = answer;
        return this;
    }

    /** Answers the removal of a deploy key: a {@link Failure}, or nothing when it is done. */
    public FakeForgejo deletedKey(final @Nullable Object answer) {
        script.deletedKey = answer;
        return this;
    }

    /**
     * Answers the create of a repository: a {@link Repository} or a {@link Failure}, and from then
     * on a read of it answers the repository given here.
     */
    public FakeForgejo createdRepository(final Object answer, final @Nullable Object afterwards) {
        script.createdRepository = answer;
        script.repositoryAfterCreate = afterwards;
        return this;
    }

    /**
     * Returns the clients of this one instance: its API and its web root, and no other address.
     *
     * @param api The one API address a build call may name.
     * @return They.
     */
    public ForgejoReader.Clients clients(final String api) {
        return new ForgejoReader.Clients() {
            @Override
            public Forgejo api(final String asked) {
                script.addresses.add(asked);
                if (!asked.equals(api)) {
                    throw new IllegalArgumentException("not this instance's API");
                }
                return FakeForgejo.this;
            }

            @Override
            public Forgejo web(final String asked) {
                script.addresses.add(asked);
                if (!asked.equals(web.toString())) {
                    throw new IllegalArgumentException("not this instance's address");
                }
                return FakeForgejo.this;
            }
        };
    }

    // --- what was asked ---

    /** Returns every call asked, in order. */
    public List<Call> calls() {
        return List.copyOf(script.calls);
    }

    /** Returns what each call asked, in order. */
    public List<String> asked() {
        return script.calls.stream()
                .map(call -> (call.what() + " " + call.detail()).strip())
                .toList();
    }

    /** Returns every address a client was asked for. */
    public List<String> addresses() {
        return List.copyOf(script.addresses);
    }

    // --- the interface ---

    @Override
    public URI webRoot() {
        return web;
    }

    @Override
    public URI authorizeEndpoint() {
        return web.resolve("login/oauth/authorize");
    }

    @Override
    public URI accessTokenEndpoint() {
        return web.resolve("login/oauth/access_token");
    }

    @Override
    public Forgejo within(final Instant until) {
        return new FakeForgejo(web, script, until);
    }

    @Override
    public Forgejo withMostAnswerBytes(final int most) {
        script.mostAnswerBytes.add(most);
        return this;
    }

    @Override
    public Page<Repository> forks(
            final String token,
            final String owner,
            final String repo,
            final int page,
            final int limit) {
        ask("forks", token, owner, repo, "page " + page);
        // An upstream nobody scripted forks of has none, as on a forge.
        return page(
                list(token, script.keyed.getOrDefault("forks", List.of()), Repository.class),
                page,
                limit,
                false);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Page<DeployKey> deployKeys(
            final String token,
            final String owner,
            final String repo,
            final int page,
            final int perPage) {
        ask("deployKeys", token, owner, repo, page + " " + perPage);
        return answer(token, script.deployKeys.apply(page), Page.class);
    }

    @Override
    public DeployKey addDeployKey(
            final String token,
            final String owner,
            final String repo,
            final CreateKeyOption option) {
        ask("addDeployKey", token, owner, repo, option.title() + " " + option.readOnly());
        return answer(token, script.addedKey, DeployKey.class);
    }

    @Override
    public void deleteDeployKey(
            final String token, final String owner, final String repo, final long id) {
        ask("deleteDeployKey", token, owner, repo, Long.toString(id));
        if (script.deletedKey != null) {
            answer(token, script.deletedKey, Object.class);
        }
    }

    @Override
    public Repository createRepository(
            final String token, final String organization, final CreateRepoOption option) {
        ask(
                "createRepository",
                token,
                organization,
                "",
                option.name()
                        + " private="
                        + option._private()
                        + " autoInit="
                        + option.autoInit()
                        + " defaultBranch="
                        + option.defaultBranch());
        if (script.repositoryAfterCreate != null) {
            script.repository = script.repositoryAfterCreate;
        }
        return answer(token, script.createdRepository, Repository.class);
    }

    @Override
    public Repository repository(final String token, final String owner, final String repo) {
        ask("repository", token, owner, repo, "");
        final Object own = script.repositories.get(owner + "/" + repo);
        return answer(token, own != null ? own : script.repository, Repository.class);
    }

    @Override
    public User user(final String token) {
        ask("user", token, "", "", "");
        return answer(token, script.user, User.class);
    }

    @Override
    public Page<PullRequest> pulls(
            final String token,
            final String owner,
            final String repo,
            final String state,
            final @Nullable String sort,
            final int page,
            final int limit) {
        ask(
                "pulls",
                token,
                owner,
                repo,
                state + (sort == null ? "" : " sort " + sort) + " page " + page);
        final List<PullRequest> all = list(token, script.pulls, PullRequest.class);
        if (script.pullsRepeatedTotal != null) {
            return new Page<>(page(all, 1, limit, false).items(), true, script.pullsRepeatedTotal);
        }
        final Page<PullRequest> read = page(all, page, limit, script.pullsCounted);
        return script.pullsEndless ? new Page<>(read.items(), true, read.total()) : read;
    }

    @Override
    public PullRequest pull(
            final String token, final String owner, final String repo, final long index) {
        ask("pull", token, owner, repo, Long.toString(index));
        return answer(token, script.pull.get(index), PullRequest.class);
    }

    @Override
    public Repository fork(
            final String token,
            final String owner,
            final String repo,
            final CreateForkOption body) {
        ask("fork", token, owner, repo, body.name() + "/" + body.organization());
        return answer(token, script.forked, Repository.class);
    }

    @Override
    public PullRequest closePull(
            final String token, final String owner, final String repo, final long index) {
        ask("closePull", token, owner, repo, Long.toString(index));
        return answer(token, script.closed, PullRequest.class);
    }

    @Override
    public List<Comment> issueComments(
            final String token,
            final String owner,
            final String repo,
            final long index,
            final @Nullable Instant since) {
        ask("issueComments", token, owner, repo, Long.toString(index));
        return list(token, script.issueComments, Comment.class);
    }

    @Override
    public Comment createIssueComment(
            final String token,
            final String owner,
            final String repo,
            final long index,
            final CreateIssueCommentOption body) {
        ask("createIssueComment", token, owner, repo, index + " " + body.body());
        return answer(token, script.postedComment, Comment.class);
    }

    @Override
    public PullRequest createPull(
            final String token,
            final String owner,
            final String repo,
            final CreatePullRequestOption body) {
        script.createdOptions.add(body);
        // A contract case holds the head the create names: the fork's owner and the branch.
        FakedCase.wrote("createPull " + body.head());
        ask(
                "createPull",
                token,
                owner,
                repo,
                body.head() + " into " + body.base() + " titled " + body.title());
        return answer(token, script.created.poll(), PullRequest.class);
    }

    @Override
    public Page<PullReview> reviews(
            final String token,
            final String owner,
            final String repo,
            final long index,
            final int page,
            final int limit) {
        ask("reviews", token, owner, repo, index + " page " + page);
        return page(list(token, script.reviews, PullReview.class), page, limit, false);
    }

    @Override
    public List<PullReviewComment> reviewComments(
            final String token,
            final String owner,
            final String repo,
            final long index,
            final long id) {
        ask("reviewComments", token, owner, repo, index + " review " + id);
        return list(token, script.reviewComments.get(id), PullReviewComment.class);
    }

    @Override
    public ServerVersion version(final String token) {
        ask("version", token, "", "", "");
        return answer(token, script.version, ServerVersion.class);
    }

    @Override
    public PullReview createReview(
            final String token,
            final String owner,
            final String repo,
            final long index,
            final CreatePullReviewOptions body) {
        for (final CreatePullReviewComment each : body.comments()) {
            final Long onNew = each.newPosition();
            final boolean added = onNew != null && onNew > 0;
            final Long line = added ? onNew : each.oldPosition();
            final Long extra = each.extraLinesCount();
            FakedCase.wrote(
                    "openThread "
                            + each.path()
                            + (added ? " new " : " old ")
                            + line
                            + (extra == null || extra == 0 ? "" : "-" + (line + extra))
                            + ": "
                            + each.body());
        }
        ask("createReview", token, owner, repo, index + " on " + body.commitId());
        return answer(token, script.createdReviews.poll(), PullReview.class);
    }

    @Override
    public Branch branch(
            final String token, final String owner, final String repo, final String branch) {
        ask("branch", token, owner, repo, branch);
        return answer(token, script.branches.get(branch), Branch.class);
    }

    @Override
    public Page<ActionRun> runs(
            final String token,
            final String owner,
            final String repo,
            final String sha,
            final int page,
            final int limit) {
        ask("runs", token, owner, repo, sha + " page " + page);
        return page(list(token, script.runs.get(sha), ActionRun.class), page, limit, true);
    }

    @Override
    public List<ActionRunJob> jobs(
            final String token, final String owner, final String repo, final long runId) {
        ask("jobs", token, owner, repo, Long.toString(runId));
        return list(token, script.jobs.get(runId), ActionRunJob.class);
    }

    @Override
    public JobLog jobLogs(
            final String token,
            final String owner,
            final String repo,
            final long jobId,
            final int tailBytes) {
        ask("jobLogs", token, owner, repo, jobId + " last " + tailBytes);
        return new JobLog(answer(token, script.logs.get(jobId), String.class), false)
                .last(tailBytes);
    }

    @Override
    public User profile(final String token, final String login) {
        ask("profile", token, "", "", login);
        return answer(token, script.keyed.get("profile:" + login), User.class);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Page<PublicKey> userKeys(
            final String token, final String login, final int page, final int limit) {
        ask("userKeys", token, "", "", login + " page " + page + " of " + limit);
        if (script.keyed.get("keys:" + login) instanceof Page<?> fixed) {
            return (Page<PublicKey>) fixed;
        }
        return page(
                list(token, script.keyed.get("keys:" + login), PublicKey.class),
                page,
                limit,
                false);
    }

    @Override
    public List<String> plainKeys(final String login) {
        askPublic("plainKeys", login);
        return list("", script.keyed.get("plain:" + login), String.class);
    }

    @Override
    public Organization organization(final String token, final String org) {
        ask("organization", token, "", "", org);
        return answer(token, script.keyed.get("organization"), Organization.class);
    }

    @Override
    public OrganizationPermissions organizationPermissions(
            final String token, final String login, final String org) {
        ask("organizationPermissions", token, "", "", login + " " + org);
        return answer(token, script.keyed.get("permissions"), OrganizationPermissions.class);
    }

    @Override
    @SuppressWarnings("unchecked")
    public Page<Repository> orgRepositories(
            final String token, final String org, final int page, final int limit) {
        ask("orgRepositories", token, "", "", org + " page " + page);
        if (script.keyed.get("repositories") instanceof Page<?> fixed) {
            return (Page<Repository>) fixed;
        }
        return page(
                list(token, script.keyed.get("repositories"), Repository.class),
                page,
                limit,
                false);
    }

    /** The most rows Forgejo puts on a page by default, whatever limit is asked. */
    private static final int MOST_ROWS = 50;

    @Override
    @SuppressWarnings("unchecked")
    public Page<Repository> userRepositories(final String token, final int page, final int limit) {
        ask("userRepositories", token, "", "", "page " + page + " limit " + limit);
        if (script.keyed.get("reachable") instanceof Page<?> fixed) {
            return (Page<Repository>) fixed;
        }
        // The hardest instance to read whole: it caps the page and sends no paging headers, so the
        // client takes a page shorter than the limit asked for the last.
        final Page<Repository> capped =
                page(
                        list(token, script.keyed.get("reachable"), Repository.class),
                        page,
                        Math.min(limit, MOST_ROWS),
                        false);
        return new Page<>(capped.items(), capped.items().size() >= limit, null);
    }

    @Override
    public Page<Commit> commits(
            final String token,
            final String owner,
            final String repo,
            final int page,
            final int limit) {
        ask("commits", token, owner, repo, "page " + page + " limit " + limit);
        return page(
                list(token, script.keyed.get("commits:" + owner + "/" + repo), Commit.class),
                page,
                limit,
                false);
    }

    // --- answering ---

    /** A call that carries no token: a person's public profile and keys. */
    private void askPublic(final String what, final String detail) {
        script.calls.add(new Call(what, "", "", "", detail, deadline));
    }

    /** The client calls that write; a contract case holds the adapter to the ones it names. */
    private static final java.util.Set<String> WRITES =
            java.util.Set.of(
                    "addDeployKey",
                    "deleteDeployKey",
                    "createRepository",
                    "fork",
                    "closePull",
                    "createIssueComment");

    private void ask(
            final String what,
            final String token,
            final String owner,
            final String repo,
            final String detail) {
        script.calls.add(new Call(what, token, owner, repo, detail, deadline));
        if (WRITES.contains(what)) {
            FakedCase.wrote(what);
        }
        if (script.pinFirst && script.token == null) {
            script.token = token;
        }
        if (script.token != null && !script.token.equals(token)) {
            throw new IllegalStateException("a call carried another token than the one lent");
        }
        if (script.repositoryName != null
                && !owner.isEmpty()
                && !script.repositoryName.equals(owner + "/" + repo)) {
            throw new IllegalStateException(
                    "a call named another repository: " + owner + "/" + repo);
        }
        final String wanted = script.expected.get(what);
        if (wanted != null && !wanted.equals(detail)) {
            throw new IllegalStateException("a call asked otherwise: " + what + " " + detail);
        }
    }

    private static <T> T answer(
            final String token, final @Nullable Object scripted, final Class<T> type) {
        if (scripted instanceof Failure failure) {
            throw ForgejoException.of(
                    failure.kind(), "Forgejo refused the call made with " + token, failure.delay());
        }
        if (scripted instanceof RuntimeException thrown) {
            throw thrown;
        }
        if (!type.isInstance(scripted)) {
            throw new AssertionError("the fake has no " + type.getSimpleName() + " scripted");
        }
        return type.cast(scripted);
    }

    private static <T> List<T> list(
            final String token, final @Nullable Object scripted, final Class<T> type) {
        final List<?> all = answer(token, scripted, List.class);
        return all.stream().map(type::cast).toList();
    }

    private static <T> Page<T> page(
            final List<T> all, final int page, final int limit, final boolean counted) {
        final int from = Math.min(all.size(), (page - 1) * limit);
        final int to = Math.min(all.size(), from + limit);
        return new Page<>(
                all.subList(from, to), to < all.size(), counted ? (long) all.size() : null);
    }

    // --- the model, built by name ---

    /**
     * Makes a model record from the components named, leaving every other one null.
     *
     * @param type The record.
     * @param pairs Each component's name followed by its value.
     * @param <T> The record's type.
     * @return It.
     */
    public static <T extends Record> T make(final Class<T> type, final Object... pairs) {
        final RecordComponent[] components = type.getRecordComponents();
        final Object[] values = new Object[components.length];
        for (int index = 0; index < pairs.length; index += 2) {
            final String name = (String) pairs[index];
            final int at =
                    Arrays.stream(components).map(RecordComponent::getName).toList().indexOf(name);
            if (at < 0) {
                throw new IllegalArgumentException(type.getSimpleName() + " has no " + name);
            }
            values[at] = pairs[index + 1];
        }
        try {
            final Constructor<T> canonical =
                    type.getDeclaredConstructor(
                            Arrays.stream(components)
                                    .map(RecordComponent::getType)
                                    .toArray(Class<?>[]::new));
            return canonical.newInstance(values);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException(ex);
        }
    }

    /** A run of a workflow. */
    public static ActionRun run(
            final long id,
            final String workflow,
            final String status,
            final @Nullable String event,
            final @Nullable String page) {
        return make(
                ActionRun.class,
                "id",
                id,
                "workflowId",
                workflow,
                "status",
                status,
                "event",
                event,
                "htmlUrl",
                page);
    }

    /** A run of a workflow, without trigger or page. */
    public static ActionRun run(final long id, final String workflow, final String status) {
        return run(id, workflow, status, null, null);
    }

    /** A job of a run. */
    public static ActionRunJob job(
            final @Nullable Long id, final String name, final String status) {
        return make(ActionRunJob.class, "id", id, "name", name, "status", status);
    }

    /** A branch whose newest commit has this id and message. */
    public static Branch branch(final String sha, final @Nullable String message) {
        return make(
                Branch.class, "commit", make(PayloadCommit.class, "id", sha, "message", message));
    }

    /** A repository with its full name and default branch. */
    public static Repository repository(
            final String fullName, final @Nullable String defaultBranch) {
        return make(
                Repository.class,
                "fullName",
                fullName,
                "defaultBranch",
                defaultBranch,
                "htmlUrl",
                "https://forge.example/" + fullName);
    }

    /**
     * A fork of a repository, as Forgejo lists it: its full name, that it is a fork, its parent.
     */
    public static Repository forkOf(final String fullName, final String parent) {
        return make(
                Repository.class,
                "fullName",
                fullName,
                "name",
                fullName.substring(fullName.indexOf('/') + 1),
                "fork",
                true,
                "parent",
                make(Repository.class, "fullName", parent));
    }

    /** An account. */
    public static User user(final long id, final String login) {
        return make(User.class, "id", id, "login", login);
    }

    /** An open pull request from a repository's branch into another branch. */
    public static PullRequest pullRequest(
            final long number, final String head, final String headRepository, final String base) {
        return make(
                PullRequest.class,
                "number",
                number,
                "state",
                "open",
                "head",
                make(PRBranchInfo.class, "ref", head, "repo", repository(headRepository, null)),
                "base",
                make(PRBranchInfo.class, "ref", base));
    }

    /** A created pull request, with its number alone. */
    public static PullRequest numbered(final @Nullable Long number) {
        return make(PullRequest.class, "number", number);
    }
}
