package org.fuin.porelo.build.forgejo.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.build.api.ReviewReader;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.build.api.review.ProfileCheck;
import org.fuin.porelo.build.api.review.SarifReading;
import org.fuin.porelo.build.api.review.SarifRefused;
import org.fuin.porelo.build.review.Caused;
import org.fuin.porelo.build.review.ProfileResult;
import org.fuin.porelo.build.review.PullBody;
import org.fuin.porelo.build.review.ReviewPage;
import org.fuin.porelo.build.review.ReviewRefusal;
import org.fuin.porelo.build.review.Submission;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.Forgejo;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.Page;
import org.fuin.porelo.forge.forgejo.model.Branch;
import org.fuin.porelo.forge.forgejo.model.CreatePullRequestOption;
import org.fuin.porelo.forge.forgejo.model.PRBranchInfo;
import org.fuin.porelo.forge.forgejo.model.PayloadCommit;
import org.fuin.porelo.forge.forgejo.model.PullRequest;
import org.fuin.porelo.forge.forgejo.model.PullReview;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.fuin.porelo.forge.forgejo.model.User;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Answers Porelo's review contract for Forgejo: a pull request's facts, the open one of a branch,
 * opening one, its conversation as profile 2 pages and one released result written as a comment on
 * lines. Forgejo has no reply to a review comment and no call to resolve a conversation, so neither
 * function is served. Every call takes the instance's web address and the token lent for it, keeps
 * neither, asks the instance's Forgejo client nothing before its arguments are checked, ends within
 * its own length, judges a failure by the client's kind alone, and reaches no verdict.
 */
public final class ForgejoReviewReader implements ReviewReader {

    /** The status of a request Forgejo read and finds invalid. */
    private static final int UNPROCESSABLE = 422;

    /** At most this many reviews per page Forgejo is asked for. */
    static final int PER_PAGE = 50;

    /** At most this many pages of reviews or pull requests one call reads. */
    static final int PAGES = 10;

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,100}");

    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._/-]{1,255}");

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private final ForgejoCalls calls;

    private final ReviewPage.Writer pages;

    /**
     * Constructor.
     *
     * @param instances Gives the Forgejo client of an instance by its web root.
     * @param call How long one call may take, all its requests together.
     * @param clock What time it is, for what a call has left.
     */
    public ForgejoReviewReader(Function<String, Forgejo> instances, Duration call, Clock clock) {
        this(instances, call, clock, ReviewPage::document);
    }

    /** With a writer of its own, as a test of a page that cannot be written makes it. */
    ForgejoReviewReader(
            Function<String, Forgejo> instances,
            Duration call,
            Clock clock,
            ReviewPage.Writer pages) {
        this.pages = pages;
        this.calls = new ForgejoCalls(instances, call, clock);
    }

    @Override
    public ReviewFacts pullRequest(ForgeAccess access, String url) {
        final Forgejo instance = instance(access.api());
        final Address at = Address.pullRequest(instance.webRoot(), url);
        final Forgejo client = within(instance);
        return answering(
                () -> {
                    final PullRequest pull =
                            client.pull(access.token(), at.owner(), at.repo(), at.number());
                    return facts(client, access.token(), at, pull);
                },
                ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
    }

    @Override
    public ReviewAccount account(ForgeAccess access) {
        final Forgejo client = within(instance(access.api()));
        final ReviewFacts.@Nullable Account account;
        try {
            account = account(client.user(access.token()));
        } catch (ForgejoException ex) {
            if (ex.status() == 403 && ex.kind() == FailureKind.CREDENTIAL_REFUSED) {
                // Forgejo took the token but its scope does not reach the account.
                throw Caused.by(new ForgeReviewRefused(ForgeReviewRefused.Reason.NO_ACCOUNT), ex);
            }
            // The account has nothing to miss: not finding it says the token reaches no account.
            throw refused(ex, false, ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
        }
        if (account == null) {
            throw new IllegalStateException("Forgejo answered an account with no id or login");
        }
        return new ReviewAccount(account.id(), account.login());
    }

    @Override
    public SignInGrant signIn(String api, @Nullable String clientId) {
        return ForgejoSignIn.grant(instance(api), clientId);
    }

    /**
     * Finds the open pull request from a branch, of a fork when one is named.
     *
     * @param access The instance and the token.
     * @param upstream The repository the pull request goes into.
     * @param branch The branch's name.
     * @param from The owner of the fork the branch lies in, or {@code null} for the repository's
     *     own branch.
     * @return The pull request's address and number, or {@code null} when none is open.
     */
    @Override
    public @Nullable FoundPullRequest pullRequestOf(
            ForgeAccess access, String upstream, String branch, @Nullable String from) {
        final Forgejo instance = instance(access.api());
        final Address at = Address.upstream(instance.webRoot(), upstream);
        requireBranch(branch);
        requireOwner(from);
        final Forgejo client = within(instance);
        return answering(
                () -> {
                    for (int page = 1; page <= PAGES; page++) {
                        final Page<PullRequest> pulls =
                                client.pulls(
                                        access.token(),
                                        at.owner(),
                                        at.repo(),
                                        "open",
                                        null,
                                        page,
                                        PER_PAGE);
                        for (final PullRequest pull : pulls.items()) {
                            final PRBranchInfo head = pull.head();
                            if (head != null
                                    && branch.equals(head.ref())
                                    && fromHead(head, at, from)
                                    && pull.number() != null
                                    && pull.number() > 0) {
                                return new FoundPullRequest(at.pull(pull.number()), pull.number());
                            }
                        }
                        if (!pulls.more()) {
                            return null;
                        }
                    }
                    throw new IllegalStateException(
                            "too many open pull requests to read in one call");
                },
                ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
    }

    /**
     * Opens the pull request of a branch, of a fork's when one is named, with a description; or
     * answers the one open from it, so a call cut off before its answer finds it open when asked
     * again.
     *
     * @param access The instance and the token.
     * @param upstream The repository the pull request goes into.
     * @param branch The branch to open from.
     * @param title The title, or {@code null} or blank for the subject of the branch's newest
     *     commit.
     * @param from The owner of the fork the branch lies in, or {@code null} for the repository's
     *     own branch.
     * @param body The description, or {@code null} for none; it is held to the text rules of a
     *     posted document and a mention in it is made a code span.
     * @return The pull request's address and whether this call opened it.
     */
    @Override
    public org.fuin.porelo.build.api.PullRequest open(
            ForgeAccess access,
            String upstream,
            String branch,
            @Nullable String title,
            @Nullable String from,
            @Nullable String body) {
        final Forgejo instance = instance(access.api());
        final Address at = Address.upstream(instance.webRoot(), upstream);
        requireBranch(branch);
        requireOwner(from);
        final String described = description(body);
        final Forgejo client = within(instance);
        final String token = access.token();
        return answering(
                () -> {
                    final String base =
                            base(client.repository(token, at.owner(), at.repo()).defaultBranch());
                    final Long open = openFrom(client, token, at, branch, from, base);
                    if (open != null) {
                        return new org.fuin.porelo.build.api.PullRequest(
                                at.pull(open), open, false);
                    }
                    final String named =
                            title != null && !title.isBlank()
                                    ? title
                                    : subject(client, token, at, from, branch);
                    final PullRequest created;
                    try {
                        created =
                                client.createPull(
                                        token,
                                        at.owner(),
                                        at.repo(),
                                        new CreatePullRequestOption(
                                                null,
                                                null,
                                                base,
                                                described,
                                                null,
                                                from == null ? branch : from + ":" + branch,
                                                null,
                                                null,
                                                named));
                    } catch (ForgejoException ex) {
                        throw unopened(ex);
                    }
                    final Long number = created.number();
                    if (number == null || number < 1) {
                        // It may stand; asking again finds it open.
                        throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
                    }
                    return new org.fuin.porelo.build.api.PullRequest(at.pull(number), number, true);
                },
                ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
    }

    /**
     * The number of the pull request open from the repository's own branch into the base, read to
     * the end of the list and no further than its first page counted; a fork's branch of the same
     * name is somebody else's.
     */
    private static @Nullable Long openFrom(
            Forgejo client,
            String token,
            Address at,
            String branch,
            @Nullable String from,
            String base) {
        long seen = 0;
        @Nullable Long counted = null;
        final Set<Long> numbers = new HashSet<>();
        for (int page = 1; ; page++) {
            final Page<PullRequest> pulls =
                    client.pulls(token, at.owner(), at.repo(), "open", null, page, PER_PAGE);
            if (page == 1) {
                counted = pulls.total();
            }
            for (final PullRequest pull : pulls.items()) {
                if (pull.number() != null && !numbers.add(pull.number())) {
                    // A repeated row would count toward the total and hide the one still open.
                    throw new IllegalStateException(
                            "Forgejo listed an open pull request twice; nothing is opened");
                }
                final PRBranchInfo head = pull.head();
                final PRBranchInfo into = pull.base();
                if (head != null
                        && into != null
                        && branch.equals(head.ref())
                        && base.equals(into.ref())
                        && fromHead(head, at, from)
                        && pull.number() != null
                        && pull.number() > 0) {
                    return pull.number();
                }
            }
            seen += pulls.items().size();
            if (!pulls.more() || pulls.items().isEmpty() || counted != null && seen >= counted) {
                return null;
            }
            if (counted == null && page >= PAGES) {
                throw new IllegalStateException("too many open pull requests to read in one call");
            }
        }
    }

    /**
     * Why a create was not answered: a refused credential, a missing repository and a rate limit as
     * the reading side names them; anything else may have opened it, so the call is retryable and
     * the retry finds it open.
     */
    private static RuntimeException unopened(ForgejoException ex) {
        return switch (ex.kind()) {
            case CREDENTIAL_REFUSED, NOT_FOUND, RATE_LIMITED ->
                    refused(ex, false, ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
            case WRITE_OUTCOME_UNKNOWN, REFUSED, MALFORMED, UNAVAILABLE ->
                    Caused.by(new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE), ex);
        };
    }

    /**
     * Refuses a branch git would not name, before any request: segments of {@code [A-Za-z0-9._-]},
     * none empty or starting with a dot.
     */
    private static void requireBranch(String branch) {
        if (!BRANCH.matcher(branch).matches()) {
            throw invalid("branch");
        }
        for (final String segment : branch.split("/", -1)) {
            if (segment.isEmpty() || segment.startsWith(".")) {
                throw invalid("branch");
            }
        }
    }

    /**
     * The first line of the message of the branch's newest commit, or the branch's name when it has
     * none. A branch Forgejo does not know is no branch to open a pull request from.
     */
    private static String subject(
            Forgejo client, String token, Address at, @Nullable String from, String branch) {
        final Branch found;
        try {
            found =
                    from == null
                            ? client.branch(token, at.owner(), at.repo(), branch)
                            : client.branch(token, from, forkOf(client, token, at, from), branch);
        } catch (ForgejoException ex) {
            if (ex.kind() == FailureKind.NOT_FOUND) {
                throw Caused.by(new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE), ex);
            }
            throw ex;
        }
        final PayloadCommit commit = found.commit();
        final String said = commit == null ? null : commit.message();
        final String message = said == null ? "" : said.strip();
        final int end = message.indexOf('\n');
        final String first = (end < 0 ? message : message.substring(0, end)).strip();
        return first.isEmpty() ? branch : first;
    }

    /**
     * The name of the account's fork of the upstream, under whatever name it bears now.
     *
     * @throws ForgeReviewRefused When the account holds no fork of the upstream, or the upstream
     *     lists more forks than one call reads.
     * @throws ForgejoException When Forgejo fails the listing.
     */
    private static String forkOf(Forgejo client, String token, Address at, String from) {
        final Repository fork;
        try {
            fork = ForgejoForks.of(client, token, at.owner(), at.repo(), from);
        } catch (ForgejoForks.TooMany ex) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
        if (fork == null) {
            throw new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
        }
        return ForgejoForks.name(fork);
    }

    @Override
    public ConversationPage comments(ForgeAccess access, String url, @Nullable String cursor) {
        final Forgejo instance = instance(access.api());
        final Address at = Address.pullRequest(instance.webRoot(), url);
        final ReviewPage.Cursor from;
        try {
            from = ReviewPage.Cursor.of(cursor);
        } catch (ReviewPage.BadCursor ex) {
            throw invalid("cursor");
        }
        final Forgejo client = within(instance);
        final ReviewPage.Page page =
                answering(
                        () -> {
                            final ReviewFacts facts = facts(client, access.token(), at);
                            final ForgejoReviewRead.Read read =
                                    ForgejoReviewRead.read(
                                            at.host(), conversation(client, access.token(), at));
                            final ReviewPage.Run run =
                                    new ReviewPage.Run(
                                            facts.repository(),
                                            url,
                                            facts.head(),
                                            facts.mergeBase());
                            return ReviewPage.page(
                                    read.results(),
                                    read.complete(),
                                    from,
                                    (taken, word) -> pages.write(run, taken, word));
                        },
                        ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
        final byte[] document = page.text().getBytes(StandardCharsets.UTF_8);
        try {
            ProfileCheck.check(ProfileCheck.Channel.ADAPTER, SarifReading.read(document));
        } catch (SarifRefused ex) {
            // A page this adapter wrote that profile 2 refuses is its own fault, never sent on.
            throw new IllegalStateException(
                    "the adapter wrote a page profile 2 refuses: " + ex.rule() + " at " + ex.path(),
                    ex);
        }
        return new ConversationPage(document, page.cursor());
    }

    @Override
    public String post(ForgeAccess access, String url, String document, boolean opens) {
        if (!opens) {
            // Forgejo has no reply to a review comment: refused before anything is judged or sent.
            throw new FunctionNotSupported("comment");
        }
        final Forgejo instance = instance(access.api());
        final Address at = Address.pullRequest(instance.webRoot(), url);
        final byte[] bytes = document.getBytes(StandardCharsets.UTF_8);
        Submission.requireOpens(bytes, true);
        try {
            ProfileCheck.check(ProfileCheck.Channel.TASK, SarifReading.read(bytes));
        } catch (SarifRefused ex) {
            throw ForgeReviewRefused.notInProfile(
                    ex.path().isEmpty() ? ex.rule().text() : ex.path());
        }
        final JsonNode run;
        try {
            run = JSON.readTree(bytes).path("runs").path(0);
        } catch (IOException ex) {
            throw new IllegalStateException("a submission SARIF read is no JSON", ex);
        }
        if (!url.equals(run.path("properties").path("porelo/pullRequest").asText())) {
            throw ForgeReviewRefused.notInProfile("runs[0].properties.porelo/pullRequest");
        }
        // A resolve list posted with the result would leave the threads open without a word.
        if (run.path("properties").has("porelo/resolveThreads")) {
            throw ForgeReviewRefused.notInProfile("runs[0].properties.porelo/resolveThreads");
        }
        final JsonNode results = run.path("results");
        if (!results.isArray() || results.size() != 1) {
            throw ForgeReviewRefused.notInProfile("runs[0].results");
        }
        if (results.get(0).path("properties").has("porelo/judgment")) {
            throw ForgeReviewRefused.notInProfile("runs[0].results[0].properties.porelo/judgment");
        }
        final String commit =
                run.path("versionControlProvenance").path(0).path("revisionId").asText();
        final Forgejo client = within(instance);
        final ForgejoReviewWrite.Call call;
        try {
            call = ForgejoReviewWrite.render(results.get(0), commit);
            ForgejoReviewWrite.requireLinesKept(client, access.token(), call);
        } catch (ReviewRefusal ex) {
            throw ForgeReviewRefused.notInProfile("runs[0].results[0]." + ex.path());
        } catch (ForgejoException ex) {
            // Nothing is written yet, so a lost answer is no write of unknown outcome.
            throw refused(ex, false, ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
        }
        try {
            return ForgejoReviewWrite.send(
                    client, access.token(), at.owner(), at.repo(), at.number(), call);
        } catch (ForgejoException ex) {
            if (ex.kind() == FailureKind.REFUSED) {
                throw notTaken(ex, call);
            }
            throw refused(ex, true, ForgeReviewRefused.Reason.NO_SUCH_PULL_REQUEST);
        } catch (IllegalStateException ex) {
            // The comment was written; only its id is unknown, so the write must not be repeated.
            throw Caused.byForge(
                    new ForgeReviewRefused(ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN), ex);
        }
    }

    /**
     * A comment Forgejo refused, which it does only before it writes one: named, so that the person
     * can change it or release it again. The lines are the reason where Forgejo finds the comment
     * itself invalid, since it limits how many one may span.
     */
    private static ForgeReviewRefused notTaken(
            ForgejoException refusal, ForgejoReviewWrite.Call call) {
        final boolean lines = call.onSeveralLines() && refusal.status() == UNPROCESSABLE;
        return Caused.by(
                ForgeReviewRefused.notInProfile(
                        lines ? "runs[0].results[0].region" : "runs[0].results[0]"),
                refusal);
    }

    private static ReviewFacts facts(Forgejo client, String token, Address at) {
        return facts(client, token, at, client.pull(token, at.owner(), at.repo(), at.number()));
    }

    private static ReviewFacts facts(Forgejo client, String token, Address at, PullRequest pull) {
        final PRBranchInfo head = pull.head();
        final PRBranchInfo base = pull.base();
        if (head == null || base == null) {
            throw new IllegalStateException(
                    "Forgejo answered a pull request without its head or base");
        }
        final boolean merged = Boolean.TRUE.equals(pull.merged());
        final boolean closed = !merged && "closed".equals(pull.state());
        // The base repository keeps a pull request's head commit when its fork is deleted.
        final Repository source =
                head.repo() == null && (merged || closed) ? base.repo() : head.repo();
        if (source == null) {
            throw new IllegalStateException(
                    "Forgejo names no repository for the pull request's head; its fork is gone");
        }
        final String repository = source.htmlUrl();
        if (repository == null
                || !repository.startsWith("https://")
                || repository.length() > 2048) {
            throw new IllegalStateException(
                    "Forgejo answered a head repository that is no https address");
        }
        final String headSha = commit(head.sha(), "head");
        final String baseSha = commit(base.sha(), "base");
        final String mergeBase = commit(pull.mergeBase(), "merge base");
        final ReviewFacts.State state =
                merged
                        ? ReviewFacts.State.MERGED
                        : closed ? ReviewFacts.State.CLOSED : ReviewFacts.State.OPEN;
        final OffsetDateTime decided = merged ? pull.mergedAt() : closed ? pull.closedAt() : null;
        if ((merged || closed) && decided == null) {
            throw new IllegalStateException(
                    "Forgejo answered a decided pull request without its time");
        }
        final String mergeCommit = merged ? commit(pull.mergeCommitSha(), "merge commit") : null;
        final String mergedHead = merged ? branch(base.ref()) : null;
        return new ReviewFacts(
                repository,
                headSha,
                baseSha,
                mergeBase,
                state,
                approved(client, token, at, headSha),
                mergeCommit,
                mergedHead,
                decided == null ? null : decided.toInstant().truncatedTo(ChronoUnit.SECONDS),
                account(client.user(token)),
                ForgejoPullRequests.opening(pull),
                at.number());
    }

    /**
     * Whether the latest submitted review of every reviewer at the head approves and at least one
     * does; a read cut off answers {@code false}, never a guess.
     */
    private static boolean approved(Forgejo client, String token, Address at, String head) {
        final Map<Long, PullReview> latest = new HashMap<>();
        for (int page = 1; page <= PAGES; page++) {
            final Page<PullReview> reviews =
                    client.reviews(token, at.owner(), at.repo(), at.number(), page, PER_PAGE);
            for (final PullReview review : reviews.items()) {
                final User user = review.user();
                final String state = review.state();
                // Forgejo no longer counts a dismissed review, approval or not.
                if (user == null
                        || user.id() == null
                        || state == null
                        || Boolean.TRUE.equals(review.dismissed())
                        || "PENDING".equals(state)
                        || "COMMENT".equals(state)
                        || "REQUEST_REVIEW".equals(state)) {
                    continue;
                }
                latest.merge(user.id(), review, (old, now) -> idOf(now) > idOf(old) ? now : old);
            }
            if (!reviews.more()) {
                return !latest.isEmpty()
                        && latest.values().stream()
                                .allMatch(
                                        r ->
                                                "APPROVED".equals(r.state())
                                                        && head.equals(r.commitId())
                                                        && !Boolean.TRUE.equals(r.stale()));
            }
        }
        return false;
    }

    private static long idOf(PullReview review) {
        return review.id() == null ? 0 : review.id();
    }

    /** Every submitted review and its comments, cut at {@link #PAGES} pages and then partial. */
    private static ForgejoReviewRead.Native conversation(Forgejo client, String token, Address at) {
        final List<ForgejoReviewRead.Reviewed> reviewed = new ArrayList<>();
        for (int page = 1; page <= PAGES; page++) {
            final Page<PullReview> reviews =
                    client.reviews(token, at.owner(), at.repo(), at.number(), page, PER_PAGE);
            for (final PullReview review : reviews.items()) {
                final Long id = review.id();
                // A pending review is the reading account's own, unseen by anyone else.
                if (id == null || id < 1 || "PENDING".equals(review.state())) {
                    continue;
                }
                reviewed.add(
                        new ForgejoReviewRead.Reviewed(
                                review,
                                client.reviewComments(
                                        token, at.owner(), at.repo(), at.number(), id)));
            }
            if (!reviews.more()) {
                return new ForgejoReviewRead.Native(reviewed, true);
            }
        }
        return new ForgejoReviewRead.Native(reviewed, false);
    }

    private static ReviewFacts.@Nullable Account account(@Nullable User user) {
        if (user == null || user.id() == null || user.id() < 1) {
            return null;
        }
        final String login = user.login();
        if (login == null || !ProfileResult.isName(login)) {
            return null;
        }
        return new ReviewFacts.Account(Long.toString(user.id()), login);
    }

    /**
     * Whether a head lies where the caller said: in the repository itself without a {@code from},
     * else in a repository of that owner.
     */
    private static boolean fromHead(PRBranchInfo head, Address at, @Nullable String from) {
        if (from == null) {
            return sameRepository(head, at);
        }
        final Repository source = head.repo();
        final User owner = source == null ? null : source.owner();
        return owner != null && from.equalsIgnoreCase(owner.login());
    }

    /** Refuses a fork owner that is no login before any request. */
    private static void requireOwner(@Nullable String from) {
        if (from != null && (!NAME.matcher(from).matches() || from.startsWith("."))) {
            throw invalid("from");
        }
    }

    /** The description as the forge receives it, or {@code null} for none. */
    private static @Nullable String description(@Nullable String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return PullBody.of(body);
        } catch (ReviewRefusal ex) {
            throw invalid("body");
        }
    }

    private static boolean sameRepository(PRBranchInfo head, Address at) {
        return head.repo() != null
                && head.repo().fullName() != null
                && head.repo().fullName().equalsIgnoreCase(at.owner() + "/" + at.repo());
    }

    private static String commit(@Nullable String sha, String what) {
        if (sha == null || !COMMIT.matcher(sha).matches()) {
            throw new IllegalStateException("Forgejo answered no full commit id for the " + what);
        }
        return sha;
    }

    private static String branch(@Nullable String ref) {
        if (ref == null || !BRANCH.matcher(ref).matches()) {
            throw new IllegalStateException(
                    "Forgejo answered a base branch this adapter cannot name");
        }
        return ref;
    }

    /** The default branch as Forgejo names it; it goes only into a request's body. */
    private static String base(@Nullable String ref) {
        if (ref == null || ref.isEmpty()) {
            throw new IllegalStateException("Forgejo answered no default branch");
        }
        return ref;
    }

    private Forgejo instance(String api) {
        return calls.instance(api);
    }

    private Forgejo within(Forgejo instance) {
        return calls.within(instance);
    }

    private <T> T answering(Supplier<T> call, ForgeReviewRefused.Reason missing) {
        try {
            return call.get();
        } catch (ForgejoException ex) {
            throw refused(ex, false, missing);
        }
    }

    /**
     * Forgejo's refusal as the contract names it, judged by its kind alone; a write that may have
     * landed is never retried, and Forgejo's words stay in the cause, for the log alone.
     */
    static RuntimeException refused(
            ForgejoException ex, boolean write, ForgeReviewRefused.Reason missing) {
        return Caused.by(named(ex, write, missing), ex);
    }

    private static RuntimeException named(
            ForgejoException ex, boolean write, ForgeReviewRefused.Reason missing) {
        return switch (ex.kind()) {
            case CREDENTIAL_REFUSED ->
                    new ForgeReviewRefused(ForgeReviewRefused.Reason.CREDENTIAL_REFUSED);
            case NOT_FOUND -> new ForgeReviewRefused(missing);
            case RATE_LIMITED -> ForgeReviewRefused.rateLimited(seconds(ex.delay()));
            case WRITE_OUTCOME_UNKNOWN ->
                    new ForgeReviewRefused(
                            write
                                    ? ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN
                                    : ForgeReviewRefused.Reason.UNREACHABLE);
            case UNAVAILABLE -> new ForgeReviewRefused(ForgeReviewRefused.Reason.UNREACHABLE);
            case REFUSED -> new IllegalStateException("Forgejo refused the call");
            // A write answered unreadably may have landed: never posted twice.
            case MALFORMED ->
                    write
                            ? new ForgeReviewRefused(
                                    ForgeReviewRefused.Reason.WRITE_OUTCOME_UNKNOWN)
                            : new IllegalStateException(
                                    "Forgejo answered what this adapter cannot read");
        };
    }

    /** A wait in whole seconds, rounded up; none named is no wait. */
    static long seconds(@Nullable Duration delay) {
        return delay == null ? 0 : Math.max(0, (delay.toMillis() + 999) / 1000);
    }

    private static InvalidArgument invalid(String parameter) {
        return new InvalidArgument(parameter);
    }

    /**
     * A parameter the call cannot take; its words name the parameter, never its value or a token.
     */
    public static final class InvalidArgument extends RuntimeException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param parameter Which parameter.
         */
        public InvalidArgument(String parameter) {
            super(parameter + ": not one this adapter takes");
        }

        /**
         * Constructor.
         *
         * @param parameter Which parameter.
         * @param reason Which rule refuses it, in words that hold no value.
         */
        public InvalidArgument(String parameter, String reason) {
            super(parameter + ": " + reason);
        }
    }

    /**
     * Where a call goes: the instance's web root, as its client names it, and for a pull request
     * its owner, repository and number, all on one host and path prefix.
     */
    record Address(String web, String host, String owner, String repo, long number) {

        private static final Pattern PULL =
                Pattern.compile("([^/]+)/([^/]+)/pulls/([1-9][0-9]{0,17})");

        private static final Pattern REPOSITORY = Pattern.compile("([^/]+)/([^/]+?)(?:\\.git)?/?");

        /** {@code [user@]host:owner/repo[.git]}, the form git takes for ssh without a scheme. */
        private static final Pattern SCP =
                Pattern.compile("(?:[^@/:\\s]+@)?([A-Za-z0-9.-]+):([^/:]+)/([^/:]+?)(?:\\.git)?/?");

        private static final Pattern SSH_PATH = Pattern.compile("/([^/]+)/([^/]+?)(?:\\.git)?/?");

        static Address pullRequest(URI root, String url) {
            final Matcher m = PULL.matcher(under(root, url, "url"));
            if (!m.matches()) {
                throw invalid("url");
            }
            return of(root, m.group(1), m.group(2), Long.parseLong(m.group(3)));
        }

        /** The address of a pull request of this repository. */
        String pull(long number) {
            return web + owner + "/" + repo + "/pulls/" + number;
        }

        static Address repository(URI root, String upstream) {
            final Matcher m = REPOSITORY.matcher(under(root, upstream, "upstream"));
            if (!m.matches()) {
                throw invalid("upstream");
            }
            return of(root, m.group(1), m.group(2), 0);
        }

        /**
         * The repository an upstream names: its web address under the instance's root, or an ssh
         * address, {@code [user@]host:owner/repo[.git]} or {@code
         * ssh://[user@]host[:port]/owner/repo[.git]}, on the instance's own host. The token goes
         * only to the instance.
         */
        static Address upstream(URI root, String upstream) {
            final Matcher scp = SCP.matcher(upstream);
            if (scp.matches()) {
                return onHost(root, scp.group(1), scp.group(2), scp.group(3));
            }
            if (upstream.regionMatches(true, 0, "ssh://", 0, "ssh://".length())) {
                final URI given;
                try {
                    given = new URI(upstream);
                } catch (URISyntaxException ex) {
                    throw invalid("upstream");
                }
                final Matcher path =
                        given.getRawPath() == null ? null : SSH_PATH.matcher(given.getRawPath());
                if (given.getHost() == null
                        || given.getRawQuery() != null
                        || given.getRawFragment() != null
                        || path == null
                        || !path.matches()) {
                    throw invalid("upstream");
                }
                return onHost(root, given.getHost(), path.group(1), path.group(2));
            }
            return repository(root, upstream);
        }

        private static Address onHost(URI root, String host, String owner, String repo) {
            if (!host.equalsIgnoreCase(root.getHost())) {
                throw invalid("upstream");
            }
            try {
                return of(root, owner, repo, 0);
            } catch (InvalidArgument ex) {
                throw invalid("upstream");
            }
        }

        private static Address of(URI root, String owner, String repo, long number) {
            if (!NAME.matcher(owner).matches()
                    || !NAME.matcher(repo).matches()
                    || owner.startsWith(".")
                    || repo.startsWith(".")) {
                throw invalid("url");
            }
            if (root.getHost() == null) {
                throw invalid("api");
            }
            final String host =
                    root.getHost().toLowerCase(Locale.ROOT)
                            + (root.getPort() < 0 ? "" : ":" + root.getPort());
            return new Address(web(root), host, owner, repo, number);
        }

        /** The web root as text, ending in a slash. */
        private static String web(URI root) {
            final String text = root.toString();
            return text.endsWith("/") ? text : text + "/";
        }

        /** What follows the web root in an address on the same host and prefix. */
        private static String under(URI root, String address, String parameter) {
            final String web = web(root);
            final URI given;
            try {
                given = new URI(address);
            } catch (URISyntaxException ex) {
                throw invalid(parameter);
            }
            if (given.getRawUserInfo() != null
                    || given.getRawQuery() != null
                    || given.getRawFragment() != null
                    || !address.regionMatches(true, 0, web, 0, web.length())) {
                throw invalid(parameter);
            }
            return address.substring(web.length());
        }
    }
}
