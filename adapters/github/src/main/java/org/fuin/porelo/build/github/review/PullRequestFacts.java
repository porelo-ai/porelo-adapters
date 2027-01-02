package org.fuin.porelo.build.github.review;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.build.api.PullRequestOpening;
import org.fuin.porelo.build.review.ProfileResult;
import org.fuin.porelo.build.review.PullOpenings;
import org.fuin.porelo.build.review.RefusedCharacters;
import org.fuin.porelo.forge.github.GitHub;
import org.fuin.porelo.forge.github.GitHubThreads;
import org.fuin.porelo.forge.github.model.PullRequest;
import org.fuin.porelo.forge.github.model.PullRequestReview;
import org.fuin.porelo.forge.github.model.PullRequestSimple;
import org.fuin.porelo.forge.github.model.Repository;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.jspecify.annotations.Nullable;

/**
 * A pull request's facts as GitHub answers them, read only: its repository, head, base, merge base,
 * state and the review verdict GitHub shows at its head. Nothing here writes a review or a verdict.
 */
public final class PullRequestFacts {

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,100}");

    private static final Pattern PULL =
            Pattern.compile(
                    "/([A-Za-z0-9._-]{1,100})/([A-Za-z0-9._-]{1,100})/pull/([1-9][0-9]{0,8})");

    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}");

    private static final Pattern MERGE_COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    private static final Pattern REPOSITORY =
            Pattern.compile("/([A-Za-z0-9._-]{1,100})/([A-Za-z0-9._-]{1,100})/?");

    private static final Pattern SCP =
            Pattern.compile("(?:[^@/:\\s]+@)?([A-Za-z0-9.-]+):([^/:]+)/([^/:]+?)(?:\\.git)?/?");

    private static final Pattern SSH_PATH = Pattern.compile("/([^/]+)/([^/]+?)(?:\\.git)?/?");

    private static final Pattern BRANCH = Pattern.compile("[A-Za-z0-9._/-]{1,255}");

    private final GitHub client;

    /**
     * Constructor.
     *
     * @param client The REST client.
     */
    public PullRequestFacts(GitHub client) {
        this.client = client;
    }

    /**
     * A pull request's place on GitHub.
     *
     * @param owner The repository's owner.
     * @param repo The repository's name.
     * @param number The pull request's number.
     */
    public record Address(String owner, String repo, long number) {}

    /**
     * What a pull request is.
     *
     * @param number Its number.
     * @param repository The repository's https URL.
     * @param head The head commit.
     * @param base The base branch's commit.
     * @param mergeBase The merge base of base and head.
     * @param state {@code open}, {@code merged} or {@code closed}.
     * @param approved Whether GitHub shows the head approved.
     * @param mergeCommit The merge commit, once merged and GitHub names one.
     * @param mergedHead The branch the merge went onto, once merged.
     * @param decidedAt When it was merged, or closed without a merge; {@code null} while open.
     * @param opening Who opened it, from which branch of whose repository, into what and when.
     * @param account The account the token stands for, once read; {@code null} before.
     */
    public record Facts(
            long number,
            String repository,
            String head,
            String base,
            String mergeBase,
            String state,
            boolean approved,
            @Nullable String mergeCommit,
            @Nullable String mergedHead,
            java.time.@Nullable Instant decidedAt,
            PullRequestOpening opening,
            @Nullable Account account) {

        /**
         * Returns these facts with the token's account.
         *
         * @param account The account.
         * @return The facts.
         */
        public Facts with(Account account) {
            return new Facts(
                    number,
                    repository,
                    head,
                    base,
                    mergeBase,
                    state,
                    approved,
                    mergeCommit,
                    mergedHead,
                    decidedAt,
                    opening,
                    account);
        }

        /**
         * Returns these facts with the merge commit.
         *
         * @param commit The merge commit.
         * @return The facts.
         */
        public Facts withMergeCommit(String commit) {
            return new Facts(
                    number,
                    repository,
                    head,
                    base,
                    mergeBase,
                    state,
                    approved,
                    commit,
                    mergedHead,
                    decidedAt,
                    opening,
                    account);
        }
    }

    /**
     * A GitHub account.
     *
     * @param id Its numeric id, in decimal.
     * @param login Its login.
     */
    public record Account(String id, String login) {}

    /**
     * Reads the account the token stands for.
     *
     * @param token The token lent for this call.
     * @return Its account.
     */
    public Account account(String token) {
        final var user = client.user(token);
        final String login;
        final Long id;
        if (user instanceof org.fuin.porelo.forge.github.model.PrivateUser own) {
            login = own.login();
            id = own.id();
        } else if (user instanceof org.fuin.porelo.forge.github.model.PublicUser other) {
            login = other.login();
            id = other.id();
        } else {
            throw new IllegalStateException("GitHub answered the account read with no account");
        }
        if (id == null || id <= 0 || login == null || !ProfileResult.isName(login)) {
            throw new IllegalStateException(
                    "GitHub answered the account read with no id or login of its form");
        }
        return new Account(Long.toString(id), login);
    }

    /**
     * The forge's web host for its web root, as the forge client names it: {@code github.com} for
     * {@code https://github.com/}, the host and its port for an Enterprise Server.
     *
     * @param web The web root.
     * @return The web host.
     * @throws IllegalArgumentException If the URL is no https web root.
     */
    public static String webHost(URI web) {
        final String path = web.getRawPath() == null ? "" : web.getRawPath();
        if (!"https".equals(web.getScheme())
                || web.getRawUserInfo() != null
                || web.getRawQuery() != null
                || web.getRawFragment() != null
                || web.getHost() == null
                || !(path.isEmpty() || "/".equals(path))) {
            throw new IllegalArgumentException(
                    "the web root is an https URL without user, path, query or fragment");
        }
        return web.getHost().toLowerCase(Locale.ROOT)
                + (web.getPort() == -1 ? "" : ":" + web.getPort());
    }

    /**
     * Reads a pull request's URL, which must lie on the forge the web root names.
     *
     * @param web The forge's web root.
     * @param url The pull request's URL, {@code https://<host>/<owner>/<repo>/pull/<number>}.
     * @return Its address.
     * @throws IllegalArgumentException If the URL is no pull request of that forge.
     */
    public static Address address(URI web, String url) {
        final Matcher path = matched(web, url, PULL);
        return new Address(path.group(1), path.group(2), Long.parseLong(path.group(3)));
    }

    /**
     * Reads a repository's URL, which must lie on the forge the web root names.
     *
     * @param web The forge's web root.
     * @param url The repository's URL, {@code https://<host>/<owner>/<repo>}, its name with or
     *     without one trailing {@code .git} and the path with or without a trailing slash, which
     *     git and the forge treat as one repository.
     * @return Its owner and name, as an address of number 0.
     * @throws IllegalArgumentException If the URL is no repository of that forge.
     */
    public static Address repository(URI web, String url) {
        final Matcher path = matched(web, url, REPOSITORY);
        final String name = path.group(2);
        final String repo = name.endsWith(".git") ? name.substring(0, name.length() - 4) : name;
        if (repo.isEmpty() || dots(repo)) {
            throw new IllegalArgumentException("the URL's path is not of the expected form");
        }
        return new Address(path.group(1), repo, 0);
    }

    /**
     * Reads the repository an upstream names: its https web address, or an ssh address, {@code
     * [user@]host:owner/repo[.git]} or {@code ssh://[user@]host[:port]/owner/repo[.git]}, whose
     * host is the forge's web host. The token goes only to the forge.
     *
     * @param web The forge's web root.
     * @param upstream The upstream.
     * @return Its owner and name, as an address of number 0.
     * @throws IllegalArgumentException If the upstream is no repository of that forge.
     */
    public static Address upstream(URI web, String upstream) {
        final Matcher scp = SCP.matcher(upstream);
        if (scp.matches()) {
            return onHost(web, scp.group(1), scp.group(2), scp.group(3));
        }
        if (upstream.regionMatches(true, 0, "ssh://", 0, "ssh://".length())) {
            final URI given;
            try {
                given = new URI(upstream);
            } catch (java.net.URISyntaxException ex) {
                throw new IllegalArgumentException("not a URL", ex);
            }
            final Matcher path =
                    given.getRawPath() == null ? null : SSH_PATH.matcher(given.getRawPath());
            if (given.getHost() == null
                    || given.getRawQuery() != null
                    || given.getRawFragment() != null
                    || path == null
                    || !path.matches()) {
                throw new IllegalArgumentException("the URL's path is not of the expected form");
            }
            return onHost(web, given.getHost(), path.group(1), path.group(2));
        }
        return repository(web, upstream);
    }

    private static Address onHost(URI web, String host, String owner, String repo) {
        final String root = webHost(web);
        final int colon = root.indexOf(':');
        if (!host.equalsIgnoreCase(colon < 0 ? root : root.substring(0, colon))) {
            throw new IllegalArgumentException("the URL is not on the forge's web host");
        }
        if (!NAME.matcher(owner).matches()
                || !NAME.matcher(repo).matches()
                || dots(owner)
                || dots(repo)) {
            throw new IllegalArgumentException("the URL's path is not of the expected form");
        }
        return new Address(owner, repo, 0);
    }

    /**
     * Refuses a branch git would not name, which also keeps it from altering a request's path:
     * segments of {@code [A-Za-z0-9._-]}, none empty or starting with a dot.
     *
     * @param branch The name.
     * @throws IllegalArgumentException If it is none.
     */
    public static void checkOpenBranch(String branch) {
        if (!BRANCH.matcher(branch).matches()) {
            throw new IllegalArgumentException("not a branch name");
        }
        for (final String segment : branch.split("/", -1)) {
            if (segment.isEmpty() || segment.startsWith(".")) {
                throw new IllegalArgumentException("not a branch name");
            }
        }
    }

    /**
     * The pull request's https web address on a forge.
     *
     * @param host The web host.
     * @param repository The repository.
     * @param number The pull request's number.
     * @return Its URL.
     */
    public static String webUrl(String host, Address repository, long number) {
        return "https://"
                + host
                + "/"
                + repository.owner()
                + "/"
                + repository.repo()
                + "/pull/"
                + number;
    }

    private static Matcher matched(URI web, String url, Pattern form) {
        final URI uri;
        try {
            uri = new URI(url);
        } catch (java.net.URISyntaxException ex) {
            throw new IllegalArgumentException("not a URL", ex);
        }
        final String port = uri.getPort() == -1 ? "" : ":" + uri.getPort();
        if (!"https".equals(uri.getScheme())
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || uri.getHost() == null
                || !webHost(web).equals(uri.getHost().toLowerCase(Locale.ROOT) + port)) {
            throw new IllegalArgumentException("the URL is not on the forge's web host");
        }
        final Matcher path = form.matcher(uri.getRawPath() == null ? "" : uri.getRawPath());
        if (!path.matches() || dots(path.group(1)) || dots(path.group(2))) {
            throw new IllegalArgumentException("the URL's path is not of the expected form");
        }
        return path;
    }

    /** A dot segment would name another path once the client builds its request. */
    private static boolean dots(String name) {
        return ".".equals(name) || "..".equals(name);
    }

    /**
     * Reads a pull request's facts.
     *
     * @param token The token lent for this call.
     * @param address The pull request.
     * @return Its facts.
     */
    public Facts read(String token, Address address) {
        final PullRequest pull =
                client.pull(token, address.owner(), address.repo(), address.number());
        final String head = pull.head().sha();
        final String base = pull.base().sha();
        final String mergeBase =
                client.compare(token, address.owner(), address.repo(), base, head)
                        .mergeBaseCommit()
                        .sha();
        final boolean merged = Boolean.TRUE.equals(pull.merged()) || pull.mergedAt() != null;
        final String state =
                merged ? "merged" : pull.state() == PullRequest.StateEnum.OPEN ? "open" : "closed";
        final List<PullRequestReview> reviews = reviews(token, address);
        // The repository the head is read from: a fork's for a pull request from one. The base
        // repository keeps the head commit of a decided one when its fork is deleted.
        final Repository headRepository = pull.head().repo();
        final Repository source =
                headRepository == null && !"open".equals(state)
                        ? pull.base().repo()
                        : headRepository;
        if (source == null) {
            throw new IllegalStateException(
                    "GitHub names no repository for the pull request's head; its fork is gone");
        }
        final String repository = source.htmlUrl().toString();
        // A page built on what GitHub answered must hold to the profile, or the call fails.
        if (!COMMIT.matcher(head).matches()
                || !COMMIT.matcher(base).matches()
                || !COMMIT.matcher(mergeBase).matches()
                || !repository.startsWith("https://")) {
            throw new IllegalStateException(
                    "GitHub answered a pull request whose commits or repository are not of"
                            + " their form");
        }
        return new Facts(
                address.number(),
                repository,
                head,
                base,
                mergeBase,
                state,
                approved(reviews, head),
                null,
                merged ? pull.base().ref() : null,
                decidedAt(
                        merged ? pull.mergedAt() : "closed".equals(state) ? pull.closedAt() : null),
                opening(
                        pull.user(),
                        pull.head().ref(),
                        headRepository,
                        pull.base().ref(),
                        pull.createdAt()),
                null);
    }

    /**
     * Reads a merged pull request's merge commit.
     *
     * @param graphQl The GraphQL client.
     * @param token The token lent for this call.
     * @param address The pull request.
     * @return The merge commit, written in full.
     * @throws IllegalStateException If GitHub names none or one not of a commit's form.
     */
    public static String mergeCommit(GitHubThreads graphQl, String token, Address address) {
        final String commit =
                graphQl.mergeCommit(
                        token, address.owner(), address.repo(), Math.toIntExact(address.number()));
        if (commit == null || !MERGE_COMMIT.matcher(commit).matches()) {
            throw new IllegalStateException(
                    "GitHub names no merge commit of a commit's form for a merged pull request");
        }
        return commit;
    }

    private static java.time.@Nullable Instant decidedAt(java.time.@Nullable OffsetDateTime at) {
        return at == null ? null : at.toInstant();
    }

    /**
     * Finds the open pull request from a branch of a repository into it, opening none.
     *
     * @param token The token lent for this call.
     * @param upstream The repository.
     * @param branch The branch's name.
     * @param from The owner of the fork the branch lies in, or {@code null} for the repository's
     *     own branch.
     * @return The pull request's place, or {@code null} when there is none.
     */
    public @Nullable Address openOf(
            String token, Address upstream, String branch, @Nullable String from) {
        checkBranch(branch);
        if (from != null) {
            checkOwner(from);
        }
        if (!NAME.matcher(upstream.owner()).matches()
                || !NAME.matcher(upstream.repo()).matches()
                || dots(upstream.owner())
                || dots(upstream.repo())) {
            throw new IllegalArgumentException("not a repository");
        }
        return openOfChecked(token, upstream, branch, from);
    }

    /**
     * Refuses what cannot be a repository owner's login, which also keeps it from altering a
     * request's path.
     *
     * @param owner The login.
     * @throws IllegalArgumentException If it is none.
     */
    public static void checkOwner(String owner) {
        if (!NAME.matcher(owner).matches() || dots(owner)) {
            throw new IllegalArgumentException("not an owner");
        }
    }

    /**
     * Refuses what cannot be a branch's name.
     *
     * @param branch The name.
     * @throws IllegalArgumentException If it is none.
     */
    public static void checkBranch(String branch) {
        if (branch.isEmpty()
                || branch.length() > 255
                || RefusedCharacters.find(branch) != null
                || branch.chars().anyMatch(c -> c == '\n' || c == '\t' || c == ' ' || c == ':')) {
            throw new IllegalArgumentException("not a branch name");
        }
    }

    private @Nullable Address openOfChecked(
            String token, Address upstream, String branch, @Nullable String from) {
        final List<PullRequestSimple> open =
                client.pullsOfHead(
                                token,
                                upstream.owner(),
                                upstream.repo(),
                                (from == null ? upstream.owner() : from) + ":" + branch,
                                "open",
                                1,
                                2)
                        .items();
        if (open.isEmpty()) {
            return null;
        }
        return new Address(upstream.owner(), upstream.repo(), open.get(0).number());
    }

    private List<PullRequestReview> reviews(String token, Address address) {
        final java.util.ArrayList<PullRequestReview> out = new java.util.ArrayList<>();
        for (int page = 1; page <= ConversationSource.PAGE_LIMIT; page++) {
            final var answer =
                    client.reviews(
                            token,
                            address.owner(),
                            address.repo(),
                            address.number(),
                            page,
                            ConversationSource.PER_PAGE);
            out.addAll(answer.items());
            if (!answer.more()) {
                return out;
            }
        }
        // Not every review read: approval is not shown, so the head counts as not approved.
        return List.of();
    }

    /**
     * Whether GitHub shows the head approved: each reviewer's last review on the head that is not a
     * comment is APPROVED, at least one is, and none requests changes or was dismissed.
     */
    static boolean approved(List<PullRequestReview> reviews, String head) {
        final Map<String, String> latest = new LinkedHashMap<>();
        for (final PullRequestReview review : reviews) {
            final String state = review.state();
            if ("PENDING".equals(state)
                    || "COMMENTED".equals(state)
                    || !head.equals(review.commitId())) {
                continue;
            }
            final String reviewer =
                    review.user() == null
                            ? "deleted:" + review.id()
                            : Long.toString(review.user().id());
            latest.put(reviewer, state);
        }
        return !latest.isEmpty() && latest.values().stream().allMatch("APPROVED"::equals);
    }

    /**
     * What GitHub says of where a pull request comes from and when; its head repository is none
     * once a fork is deleted, and then the owner is not said.
     */
    static PullRequestOpening opening(
            @Nullable SimpleUser user,
            @Nullable String branch,
            @Nullable Repository headRepository,
            @Nullable String base,
            @Nullable OffsetDateTime created) {
        final SimpleUser owner = headRepository == null ? null : headRepository.owner();
        return PullOpenings.of(
                user == null ? null : user.login(),
                user == null ? null : user.id(),
                branch,
                owner == null ? null : owner.login(),
                base,
                created);
    }
}
