package org.fuin.porelo.build.github;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.JobLog;
import org.fuin.porelo.forge.github.Listing;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.CommitComparison;
import org.fuin.porelo.forge.github.model.FullRepository;
import org.fuin.porelo.forge.github.model.GitRef;
import org.fuin.porelo.forge.github.model.GitRefObject;
import org.fuin.porelo.forge.github.model.Job;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullRequestReview;
import org.fuin.porelo.forge.github.model.PullRequestReviewComment;
import org.fuin.porelo.forge.github.model.PullRequestSimple;
import org.fuin.porelo.forge.github.model.PullsCreateReplyForReviewCommentRequest;
import org.fuin.porelo.forge.github.model.PullsCreateRequest;
import org.fuin.porelo.forge.github.model.PullsCreateReviewCommentRequest;
import org.fuin.porelo.forge.github.model.UsersGetAuthenticated200Response;
import org.fuin.porelo.forge.github.model.WorkflowRun;
import org.jspecify.annotations.Nullable;

/**
 * A hand-written fake of the forge client's REST interface: it answers what a test scripted and
 * records each call asked of it - its name, token, owner, repository and further arguments - and
 * the deadline a call set. It knows no URL, header or JSON.
 */
public final class FakeGitHub implements GitHub {

    /**
     * One call asked of the fake.
     *
     * @param method The interface's method.
     * @param token The token it carried.
     * @param owner The repository's owner, or "" for a call naming none.
     * @param repo The repository's name, or "".
     * @param arguments The further arguments, in order.
     */
    public record Call(
            String method,
            String token,
            String owner,
            String repo,
            List<@Nullable Object> arguments) {}

    /**
     * What every call must carry: the token lent, pinned by the first call when none is named, and
     * the repository, when one is named. A call that carries another fails at once.
     */
    public static final class Guard {

        /** The token every call carries; {@code null} until the first call names it. */
        public @Nullable String token;

        /** The repository as {@code owner/repo} every call naming one names, or {@code null}. */
        public @Nullable String repository;

        void check(final String sent, final String owner, final String repo) {
            final String lent = token;
            if (lent == null) {
                if (sent.isEmpty()) {
                    throw new IllegalStateException("a call without a token");
                }
                token = sent;
            } else if (!lent.equals(sent)) {
                throw new IllegalStateException("a call with another token than the one lent");
            }
            final String named = repository;
            if (named != null && !owner.isEmpty() && !named.equals(owner + "/" + repo)) {
                throw new IllegalStateException(
                        "a call for another repository: " + owner + "/" + repo);
            }
        }
    }

    /** What every call must carry, shared with the GraphQL fake of the same scene. */
    public final Guard guard = new Guard();

    private final URI web;

    /** Every call asked, in order. */
    public final List<Call> calls = new ArrayList<>();

    /** The deadlines set with {@link #within}, in order. */
    public final List<Instant> deadlines = new ArrayList<>();

    /** Failures to throw, by method; a method listed throws on every call. */
    public final Map<String, GitHubException> failing = new HashMap<>();

    /** Failures to throw once, by method, before the method answers. */
    public final Map<String, GitHubException> failingOnce = new HashMap<>();

    /** Branch heads, by {@code owner/repo/heads/branch}. */
    public final Map<String, String> refs = new HashMap<>();

    /** Repositories shown, by {@code owner/repo}, with their default branch. */
    public final Map<String, String> repositories = new HashMap<>();

    /** Workflow runs of a commit. */
    public final Map<String, List<WorkflowRun>> runs = new HashMap<>();

    /** Whether the runs listed are all GitHub has. */
    public boolean runsWhole = true;

    /** Jobs of a run, by its id. */
    public final Map<Long, List<Job>> jobs = new HashMap<>();

    /** Whole logs, by job id; the fake answers their tail as the client does. */
    public final Map<Long, String> logs = new HashMap<>();

    /** Pull requests, by number. */
    public final Map<Long, PullRequest> pulls = new LinkedHashMap<>();

    /** The merge base {@link #compare} answers, and the message of its base commit. */
    public String mergeBase = "";

    /** The message of the base commit {@link #compare} answers. */
    public String baseMessage = "";

    /** The reviews of every pull request, one page each. */
    public final List<Page<PullRequestReview>> reviews = new ArrayList<>();

    /** The line comments of every pull request, one page each. */
    public final List<Page<PullRequestReviewComment>> comments = new ArrayList<>();

    /** The account the token stands for. */
    public @Nullable UsersGetAuthenticated200Response user;

    /** The open pull requests from a branch, by {@code owner:branch}. */
    public final Map<String, List<PullRequestSimple>> openFrom = new HashMap<>();

    /** The number the next pull request created gets, and becomes open from its branch. */
    public int nextPull = 1;

    /** The id the next line comment written gets. */
    public long nextComment = 4467633645L;

    /**
     * Constructor.
     *
     * @param web The web root the client names for its instance.
     */
    public FakeGitHub(final String web) {
        this.web = URI.create(web);
    }

    /**
     * Returns the calls of one method.
     *
     * @param method The method's name.
     * @return Them, in order.
     */
    public List<Call> calls(final String method) {
        return calls.stream().filter(call -> call.method().equals(method)).toList();
    }

    private void asked(
            final String method,
            final String token,
            final String owner,
            final String repo,
            final @Nullable Object... arguments) {
        calls.add(new Call(method, token, owner, repo, java.util.Arrays.asList(arguments)));
        guard.check(token, owner, repo);
        final GitHubException once = failingOnce.remove(method);
        if (once != null) {
            throw once;
        }
        final GitHubException always = failing.get(method);
        if (always != null) {
            throw always;
        }
    }

    private static GitHubException missing() {
        return GitHubException.of(
                org.fuin.porelo.forge.github.FailureKind.NOT_FOUND, "Not Found", null);
    }

    @Override
    public URI webRoot() {
        return web;
    }

    @Override
    public URI deviceCodeEndpoint() {
        return web.resolve("login/device/code");
    }

    @Override
    public URI accessTokenEndpoint() {
        return web.resolve("login/oauth/access_token");
    }

    @Override
    public GitHub within(final Instant deadline) {
        deadlines.add(deadline);
        return this;
    }

    @Override
    public FullRepository repository(final String token, final String owner, final String repo) {
        asked("repository", token, owner, repo);
        final String branch = repositories.get(owner + "/" + repo);
        if (branch == null) {
            throw missing();
        }
        return Models.of(
                FullRepository.class, "fullName", owner + "/" + repo, "defaultBranch", branch);
    }

    @Override
    public PullRequest createPull(
            final String token,
            final String owner,
            final String repo,
            final PullsCreateRequest body) {
        asked("createPull", token, owner, repo, body.title(), body.head(), body.base());
        final int number = nextPull++;
        openFrom.put(
                owner + ":" + body.head(),
                List.of(Models.of(PullRequestSimple.class, "number", number, "state", "open")));
        return Models.of(PullRequest.class, "number", number);
    }

    @Override
    public UsersGetAuthenticated200Response user(final String token) {
        asked("user", token, "", "");
        if (user == null) {
            throw missing();
        }
        return user;
    }

    @Override
    public PullRequest pull(
            final String token, final String owner, final String repo, final long number) {
        asked("pull", token, owner, repo, number);
        final PullRequest pull = pulls.get(number);
        if (pull == null) {
            throw missing();
        }
        return pull;
    }

    @Override
    public Page<PullRequestSimple> pullsOfHead(
            final String token,
            final String owner,
            final String repo,
            final String head,
            final String state,
            final int page,
            final int perPage) {
        asked("pullsOfHead", token, owner, repo, head, state);
        return new Page<>(openFrom.getOrDefault(head, List.of()), false);
    }

    @Override
    public Page<PullRequestReview> reviews(
            final String token,
            final String owner,
            final String repo,
            final long number,
            final int page,
            final int perPage) {
        asked("reviews", token, owner, repo, number, page);
        return page <= reviews.size() ? reviews.get(page - 1) : new Page<>(List.of(), false);
    }

    @Override
    public Page<PullRequestReviewComment> reviewComments(
            final String token,
            final String owner,
            final String repo,
            final long number,
            final int page,
            final int perPage) {
        asked("reviewComments", token, owner, repo, number, page);
        return page <= comments.size() ? comments.get(page - 1) : new Page<>(List.of(), false);
    }

    @Override
    public PullRequestReviewComment createReviewComment(
            final String token,
            final String owner,
            final String repo,
            final long number,
            final PullsCreateReviewCommentRequest body) {
        asked(
                "createReviewComment",
                token,
                owner,
                repo,
                number,
                body.body(),
                body.path(),
                body.line(),
                body.startLine(),
                body.side());
        return Models.of(PullRequestReviewComment.class, "id", nextComment);
    }

    @Override
    public PullRequestReviewComment replyReviewComment(
            final String token,
            final String owner,
            final String repo,
            final long number,
            final long comment,
            final PullsCreateReplyForReviewCommentRequest body) {
        asked("replyReviewComment", token, owner, repo, number, comment, body.body());
        return Models.of(PullRequestReviewComment.class, "id", nextComment, "inReplyToId", comment);
    }

    @Override
    public CommitComparison compare(
            final String token,
            final String owner,
            final String repo,
            final String base,
            final String head) {
        asked("compare", token, owner, repo, base, head);
        return Models.of(
                CommitComparison.class,
                "baseCommit",
                commit(base, baseMessage),
                "mergeBaseCommit",
                commit(mergeBase, ""));
    }

    private static org.fuin.porelo.forge.github.model.Commit commit(
            final String sha, final String message) {
        return Models.of(
                org.fuin.porelo.forge.github.model.Commit.class,
                "sha",
                sha,
                "commit",
                Models.of(
                        org.fuin.porelo.forge.github.model.CommitCommit.class, "message", message));
    }

    @Override
    public GitRef ref(final String token, final String owner, final String repo, final String ref) {
        asked("ref", token, owner, repo, ref);
        final String sha = refs.get(owner + "/" + repo + "/" + ref);
        if (sha == null) {
            throw missing();
        }
        return Models.of(
                GitRef.class,
                "ref",
                "refs/" + ref,
                "_object",
                Models.of(GitRefObject.class, "type", "commit", "sha", sha));
    }

    @Override
    public Page<WorkflowRun> runs(
            final String token,
            final String owner,
            final String repo,
            final String headSha,
            final int page,
            final int perPage) {
        throw new UnsupportedOperationException("the adapter reads runs with runsUpTo");
    }

    @Override
    public Listing<WorkflowRun> runsUpTo(
            final String token,
            final String owner,
            final String repo,
            final String headSha,
            final int most) {
        asked("runsUpTo", token, owner, repo, headSha, most);
        return new Listing<>(runs.getOrDefault(headSha, List.of()), runsWhole);
    }

    @Override
    public Page<Job> jobs(
            final String token,
            final String owner,
            final String repo,
            final long run,
            final int page,
            final int perPage) {
        throw new UnsupportedOperationException("the adapter reads jobs with jobsUpTo");
    }

    @Override
    public Listing<Job> jobsUpTo(
            final String token,
            final String owner,
            final String repo,
            final long run,
            final int most) {
        asked("jobsUpTo", token, owner, repo, run, most);
        return new Listing<>(jobs.getOrDefault(run, List.of()), true);
    }

    @Override
    public JobLog jobLogs(
            final String token,
            final String owner,
            final String repo,
            final long job,
            final int tailBytes) {
        asked("jobLogs", token, owner, repo, job, tailBytes);
        final String log = logs.get(job);
        if (log == null) {
            throw missing();
        }
        return new JobLog(log, false).last(tailBytes);
    }

    /**
     * A workflow run as the client models it.
     *
     * @param id Its id.
     * @param name Its workflow's name.
     * @param status How far it is.
     * @param conclusion What became of it, or {@code null}.
     * @param event What started it, or {@code null}.
     * @return The run.
     */
    public static WorkflowRun run(
            final long id,
            final String name,
            final String status,
            final @Nullable String conclusion,
            final @Nullable String event) {
        return Models.of(
                WorkflowRun.class,
                "id",
                id,
                "name",
                name,
                "status",
                status,
                "conclusion",
                conclusion,
                "event",
                event == null ? "" : event);
    }

    /**
     * A job as the client models it.
     *
     * @param id Its id.
     * @param run Its run's id.
     * @param name Its name.
     * @param status How far it is.
     * @param conclusion What became of it, or {@code null}.
     * @param page Its page, or {@code null}.
     * @return The job.
     */
    public static Job job(
            final long id,
            final long run,
            final String name,
            final String status,
            final @Nullable String conclusion,
            final @Nullable String page) {
        return Models.of(
                Job.class,
                "id",
                id,
                "runId",
                run,
                "name",
                name,
                "status",
                Job.StatusEnum.valueOf(status.toUpperCase(java.util.Locale.ROOT)),
                "conclusion",
                conclusion == null
                        ? null
                        : Job.ConclusionEnum.valueOf(conclusion.toUpperCase(java.util.Locale.ROOT)),
                "htmlUrl",
                page);
    }

    @Override
    public String toString() {
        return "FakeGitHub" + calls;
    }
}
