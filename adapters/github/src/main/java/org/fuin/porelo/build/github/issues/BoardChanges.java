package org.fuin.porelo.build.github.issues;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.fuin.porelo.forge.github.Conditional;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.BoardSide;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * The board's change tokens. A token carries what it marks, so a token from an adapter process that
 * ended is judged by the next one; what a process keeps beside it only saves requests.
 *
 * <p>A board's token holds the time GitHub last changed the project and its fields' digest, both
 * from the one query of its fields, and the time that query was read: GitHub moves the project's
 * time when an item is added, removed or archived, a value set, or an issue on the board edited,
 * labelled, typed, assigned, transferred, closed or deleted. It does not move it when a sub-issue
 * or a blocking issue is linked, so such a link made on GitHub outside Porelo shows only once
 * something else on the board moves. A look asks that query alone. A time within {@link #SETTLING}
 * of the read is never taken as unchanged, as a second change in the same second would leave it
 * where it was.
 *
 * <p>A repository's token, for its issues not on a board, holds a digest of the repository's open
 * issues, the newest time one of them changed, and the board's time and whether it had settled. A
 * look walks the repository's open issues: with the page tags this process kept for the token each
 * unchanged page is a 304, without them each page is read and digested anew. The issues one read's
 * first page walked are kept for its later pages.
 *
 * <p>Every token names, by digests, the scope it was taken for and the credential it was taken
 * with, so a token handed in for another scope or by another credential is changed. A token that is
 * malformed, too long or of another form is changed too, never an error. A board's fields are kept
 * for {@link #SHARED_FOR}, for the pages of a read and the looks of the repositories after a
 * board's look; a write through the adapter drops them. The lock covers only what is kept, never a
 * request to GitHub; at most {@link #MOST_TOKENS} tokens and {@link #MOST_KEYS} keys are kept, the
 * least recently used dropped first.
 */
public class BoardChanges {

    /** The most tokens whose page tags are kept; an older one is walked whole at its next look. */
    static final int MOST_TOKENS = 512;

    /** The most boards whose fields are kept. */
    static final int MOST_KEYS = 256;

    /** The most reads whose walked issues are kept for their later pages. */
    static final int MOST_WALKS = 32;

    /** The most pages a look asks of one list; a longer one is never unchanged. */
    static final int MOST_PAGES = 50;

    /** The issues one page asks for, as many as GitHub gives. */
    static final int PAGE_SIZE = 100;

    /**
     * The most kept pages asked at once over all lists: a 304 costs GitHub's latency and no points,
     * and GitHub allows a hundred requests in flight.
     */
    static final int PAGES_AT_ONCE = 24;

    /** The slots of {@link #PAGES_AT_ONCE}, shared by every look of this process. */
    private final java.util.concurrent.Semaphore pageSlots =
            new java.util.concurrent.Semaphore(PAGES_AT_ONCE);

    /** The longest token Porelo gives back. */
    static final int MOST_TOKEN_LENGTH = 256;

    /** How long a board's fields read answer the reads after it without asking GitHub. */
    static final Duration SHARED_FOR = Duration.ofSeconds(60);

    /**
     * How long after GitHub's last change of a board a read must come for that time to mark it: a
     * second change in the same second would not move it, and the clocks differ.
     */
    static final Duration SETTLING = Duration.ofSeconds(60);

    /** A board token's form. */
    static final String BOARD_FORM = "b2_";

    /** A repository token's form. */
    static final String LIST_FORM = "u2_";

    /** The bytes of a digest a token carries. */
    private static final int SHORT = 8;

    /** The bytes of a board token's fields digest. */
    private static final int FIELDS = 12;

    /** The bytes of a time a token carries: unsigned epoch seconds. */
    private static final int TIME = 4;

    /**
     * A board token: time, fields digest, scope, credential, settled, read at; 50 characters,
     * within the 64 the contract's tokens take.
     */
    private static final int BOARD_BYTES = TIME + FIELDS + SHORT + SHORT + 1 + TIME;

    /** The bytes of a repository token's credential, scope and hold digests, and its nonce. */
    private static final int LIST_SHORT = 6;

    /**
     * A repository token: credential, scope, issues digest, newest, hold digest, board time, flags,
     * nonce; 58 characters.
     */
    private static final int LIST_BYTES =
            LIST_SHORT + LIST_SHORT + SHORT + TIME + LIST_SHORT + TIME + 1 + LIST_SHORT;

    /** A repository token's flag: the board's time had settled. */
    private static final int SETTLED_FLAG = 1;

    /** A repository token's flag: which of its open issues the board held was known. */
    private static final int HELD_FLAG = 2;

    /**
     * What a change token is kept for.
     *
     * @param web The instance's web root.
     * @param holder The salted digest of the token lent for the call, so another token, which may
     *     see other issues, never shares what this one saw.
     * @param scope The scope as Board names it.
     * @param which board or unlisted.
     * @param board The project of an unlisted read, "" for a board read.
     */
    public record Key(String web, String holder, String scope, String which, String board) {}

    /**
     * One page as GitHub last answered it.
     *
     * @param at Where it starts: its page number, null for the first.
     * @param etag Its tag, or null when GitHub gave none.
     * @param next Where the page after it starts, or null after the last.
     * @param full Whether it held a whole page, so a page after it may come without its tag
     *     changing.
     */
    private record PageTag(
            @Nullable String at, @Nullable String etag, @Nullable String next, boolean full) {}

    /**
     * One answer to a conditional page read.
     *
     * @param issues The issues a changed page names, pull requests left out; none for a 304.
     */
    private record Answer(
            boolean changed,
            @Nullable String etag,
            @Nullable String next,
            boolean full,
            List<Issue> issues) {}

    /** Asks one page of a list. */
    @FunctionalInterface
    private interface Asker {
        Answer ask(IssueCall call, @Nullable String at, @Nullable String etag);
    }

    /**
     * What a repository token's nonce names: the key it was taken for, its page tags and the open
     * issues they named.
     */
    private record Marked(Key key, List<PageTag> pages, List<String> ids) {}

    /**
     * One list as asked now.
     *
     * @param pages Its pages.
     * @param changed Whether any changed.
     * @param whole Whether it was asked to its end.
     * @param issues The issues its changed pages named, in order.
     */
    private record Walked(
            List<PageTag> pages, boolean changed, boolean whole, List<Issue> issues) {}

    /** A board's fields as last read, when, and within which poll's look; null outside one. */
    private record FieldsAt(ProjectFieldsRead read, Instant at, @Nullable Object look) {}

    /** A key as this adapter can follow it: a board, or a repository's issues not on a board. */
    private record Followed(
            References.Project project, References.@Nullable Repository repository) {}

    /**
     * What a board token carries.
     *
     * @param updated GitHub's last change of the project, in epoch seconds.
     * @param fields The first bytes of the fields' digest.
     * @param scope The first bytes of the scope's digest.
     * @param holder The first bytes of the credential's digest.
     * @param settled Whether the read came at least {@link #SETTLING} after that change, and every
     *     item it read was answered.
     * @param readAt When the fields were read, in epoch seconds.
     */
    private record BoardMark(
            long updated,
            byte[] fields,
            byte[] scope,
            byte[] holder,
            boolean settled,
            long readAt) {}

    /**
     * What a repository token carries.
     *
     * @param holder The first bytes of the credential's digest.
     * @param scope The first bytes of the digest of repository and board.
     * @param issues The first bytes of the digest of the repository's open issues.
     * @param newest The newest time one of them changed, in epoch seconds; 0 for none.
     * @param held The first bytes of the digest of which of them the board held.
     * @param board GitHub's last change of the board, in epoch seconds.
     * @param settled Whether the board's time had settled when it was read.
     * @param heldKnown Whether the hold was known; without it a board that moved is a change.
     * @param nonce The random bytes the kept page tags are found by.
     */
    private record ListMark(
            byte[] holder,
            byte[] scope,
            byte[] issues,
            long newest,
            byte[] held,
            long board,
            boolean settled,
            boolean heldKnown,
            byte[] nonce) {}

    private final Pace pace;

    private final SecureRandom random = new SecureRandom();

    /** The salt a lent token is digested with for what is kept, new with the process. */
    private final byte[] salt = new byte[32];

    private final Map<String, Marked> tokens = recent(MOST_TOKENS);

    private final @Nullable ListMarkFiles files;

    private final Map<String, FieldsAt> fieldReads = recent(MOST_KEYS);

    /** The open issues each read's first page walked, by its token, for the read's later pages. */
    private final Map<String, List<Issue>> walks = recent(MOST_WALKS);

    /** The last failure of GitHub's a look fell back from, kept so its words are not lost. */
    private volatile @Nullable RuntimeException fellBack;

    /**
     * Constructor.
     *
     * @param pace The pace every request goes through.
     */
    public BoardChanges(final Pace pace) {
        this(pace, null);
    }

    /**
     * Makes the tokens of an adapter process, its repository lists' tokens kept in the user's cache
     * directory between starts.
     *
     * @param pace The pace every request goes through.
     * @return The tokens.
     */
    public static BoardChanges withFiles(final Pace pace) {
        return new BoardChanges(pace, ListMarkFiles.fromEnvironment());
    }

    /**
     * Constructor.
     *
     * @param pace The pace every request goes through.
     * @param files Where repository lists' tokens are kept between starts, or null for none.
     */
    BoardChanges(final Pace pace, final @Nullable ListMarkFiles files) {
        this.pace = pace;
        this.files = files;
        random.nextBytes(salt);
    }

    /**
     * Names what a call reads, the call's token only by its salted digest.
     *
     * @param call The call.
     * @param scope The scope as Board names it.
     * @param which board or unlisted.
     * @param board The project of an unlisted read, "" for a board read.
     * @return The key.
     */
    public Key key(
            final IssueCall call, final String scope, final String which, final String board) {
        return new Key(call.web(), holder(call.token()), scope, which, board);
    }

    /**
     * Takes the change token as a read starts, so a change made while its pages are read shows at
     * the next look. A repository's read walks its open issues here once and keeps them for its
     * pages.
     *
     * <p>A key GitHub's reads cannot cover (a user's project, a scope that names nothing, a list
     * longer than {@link #MOST_PAGES} pages) or a failure of GitHub's gets a token that is changed
     * at every look.
     *
     * @param call The call.
     * @param key What is read.
     * @return The token, at most 256 characters, opaque to the caller.
     * @throws ForgeIssuesRefused RateLimited while GitHub's limit is spent.
     */
    public String mark(final IssueCall call, final Key key) {
        return mark(call, key, () -> null);
    }

    /**
     * Takes the change token as {@link #mark(IssueCall, Key)} does, a repository's token holding
     * which of its open issues the board holds, so a look after the board moved is a change only
     * when that hold changed.
     *
     * @param call The call.
     * @param key What is read.
     * @param onBoard The issues on the board, or null when they are not at hand.
     * @return The token.
     */
    public String mark(
            final IssueCall call, final Key key, final Supplier<@Nullable Set<String>> onBoard) {
        final @Nullable Followed followed = followed(key);
        if (followed == null) {
            return unfollowed();
        }
        try {
            final References.@Nullable Repository repository = followed.repository();
            if (repository == null) {
                final ProjectFieldsRead read = fields(call, followed.project());
                return boardToken(call, key, read, readAt(call, followed.project()), true);
            }
            final Walked walked = walk(call, issues(repository), List.of(), false);
            if (!walked.whole()) {
                return unfollowed();
            }
            final ProjectFieldsRead read = fields(call, followed.project());
            final byte[] nonce = new byte[LIST_SHORT];
            random.nextBytes(nonce);
            final List<String> ids = ids(walked.issues());
            final String token =
                    LIST_FORM
                            + encode(
                                    listMark(
                                            call,
                                            key,
                                            walked.issues(),
                                            heldDigest(ids, onBoard.get()),
                                            read,
                                            readAt(call, followed.project()),
                                            nonce));
            synchronized (this) {
                tokens.put(nonceName(nonce), new Marked(key, walked.pages(), ids));
                walks.put(token, List.copyOf(walked.issues()));
            }
            keep(nonceName(nonce), walked.pages(), ids);
            return token;
        } catch (final GitHubException | ForgeIssuesRefused e) {
            // The read that follows answers for GitHub; this token is changed at its next look.
            fallBack(e);
            return unfollowed();
        }
    }

    /**
     * Makes a board's token from a read of its fields.
     *
     * @param call The call, whose credential the token names.
     * @param key The board read.
     * @param read The fields as read.
     * @param readAt When they were read.
     * @param exact Whether every item the read found was answered; a token of a read that left one
     *     out is changed at its next look.
     * @return The token.
     */
    String boardToken(
            final IssueCall call,
            final Key key,
            final ProjectFieldsRead read,
            final Instant readAt,
            final boolean exact) {
        final ByteBuffer bytes = ByteBuffer.allocate(BOARD_BYTES);
        bytes.putInt((int) read.updatedAt().getEpochSecond());
        bytes.put(Arrays.copyOf(structureDigest(read), FIELDS));
        bytes.put(scopeDigest(key));
        bytes.put(stableHolder(call.token()));
        bytes.put((byte) (exact && settled(read.updatedAt(), readAt) ? 1 : 0));
        bytes.putInt((int) readAt.getEpochSecond());
        return BOARD_FORM + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.array());
    }

    /**
     * Answers whether nothing changed since the token; a token not of this adapter's forms, of
     * another scope or another credential is changed.
     *
     * <p>A board is unchanged while its fields and GitHub's time of its last change are as marked,
     * and that time had settled; its fields are asked anew at every look. A repository's issues not
     * on a board are unchanged while its open issues are as marked and the board's time is as
     * marked and had settled. A failure of GitHub's other than its rate limit answers changed.
     *
     * @param call The call.
     * @param key What is read.
     * @param since The token a read's last page answered.
     * @return Whether it is unchanged since then.
     * @throws ForgeIssuesRefused RateLimited while GitHub's limit is spent or when GitHub refused a
     *     read for its rate.
     */
    public boolean unchanged(final IssueCall call, final Key key, final String since) {
        return unchanged(call, key, since, () -> null);
    }

    /**
     * Answers as {@link #unchanged(IssueCall, Key, String)} does; a repository's issues not on a
     * board whose time moved are unchanged while the board holds the same of its open issues.
     *
     * @param call The call.
     * @param key What is read.
     * @param since The token a read's last page answered.
     * @param onBoard The issues on the board, asked only when the board's time moved; null when
     *     they are not at hand, which answers changed.
     * @return Whether it is unchanged since then.
     */
    public boolean unchanged(
            final IssueCall call,
            final Key key,
            final String since,
            final Supplier<@Nullable Set<String>> onBoard) {
        if (since.length() > MOST_TOKEN_LENGTH) {
            return false;
        }
        final @Nullable Followed followed = followed(key);
        if (followed == null) {
            return false;
        }
        try {
            final References.@Nullable Repository repository = followed.repository();
            if (repository == null) {
                final @Nullable BoardMark mark = boardMark(since);
                if (mark == null
                        || !mark.settled()
                        || !Arrays.equals(mark.scope(), scopeDigest(key))
                        || !Arrays.equals(mark.holder(), stableHolder(call.token()))
                        || future(call, mark.readAt())) {
                    return false;
                }
                final ProjectFieldsRead read = fieldsOfThisLook(call, followed.project());
                return mark.updated() == read.updatedAt().getEpochSecond()
                        && Arrays.equals(
                                mark.fields(), Arrays.copyOf(structureDigest(read), FIELDS));
            }
            final @Nullable ListMark mark = listMark(since);
            if (mark == null
                    || !Arrays.equals(mark.scope(), listScope(key))
                    || !Arrays.equals(mark.holder(), listHolder(call.token()))) {
                return false;
            }
            @Nullable Marked kept;
            synchronized (this) {
                kept = tokens.get(nonceName(mark.nonce()));
            }
            if (kept == null || !kept.key().equals(key)) {
                // A token of an ended process: its pages' tags, kept in a file, are asked anew.
                kept = kept(key, nonceName(mark.nonce()));
            }
            final List<String> ids;
            if (kept != null && kept.key().equals(key)) {
                if (walk(call, issues(repository), kept.pages(), true).changed()) {
                    return false;
                }
                ids = kept.ids();
            } else {
                // A token of an ended process, or one whose tags were dropped: its pages are
                // read and digested anew, and their tags kept for the looks after.
                final Walked walked = walk(call, issues(repository), List.of(), false);
                if (!walked.whole()
                        || !Arrays.equals(mark.issues(), issuesDigest(walked.issues()))
                        || mark.newest() != newest(walked.issues())) {
                    return false;
                }
                ids = ids(walked.issues());
                synchronized (this) {
                    tokens.put(nonceName(mark.nonce()), new Marked(key, walked.pages(), ids));
                }
                keep(nonceName(mark.nonce()), walked.pages(), ids);
            }
            final ProjectFieldsRead read = fields(call, followed.project());
            if (mark.settled() && mark.board() == read.updatedAt().getEpochSecond()) {
                // Nothing on the board moved, so it holds the same of the repository's issues.
                return true;
            }
            final byte @Nullable [] held = mark.heldKnown() ? heldDigest(ids, onBoard.get()) : null;
            return held != null && Arrays.equals(held, mark.held());
        } catch (final GitHubException | ForgeIssuesRefused e) {
            fallBack(e);
            return false;
        }
    }

    /**
     * Returns the open issues a read's first page walked, for its later pages; asks GitHub nothing.
     *
     * @param token The read's token.
     * @return The issues, pull requests left out, or null when this process holds none for it.
     */
    @Nullable List<Issue> walked(final String token) {
        synchronized (this) {
            return walks.get(token);
        }
    }

    /**
     * Returns the last failure of GitHub's a mark or a look fell back from to a full read, GitHub's
     * own words in it or in its cause.
     *
     * @return The failure, or null while none came.
     */
    @Nullable RuntimeException lastFailure() {
        return fellBack;
    }

    /** Drops every board's fields kept, as a write through this adapter may have changed any. */
    public void forget() {
        synchronized (this) {
            fieldReads.clear();
        }
    }

    /**
     * Returns a board's fields, read at most once in {@link #SHARED_FOR} for a token and a board.
     *
     * @param call The call.
     * @param project The board.
     * @return Its fields.
     * @throws ForgeIssuesRefused NoSuchScope for a project GitHub does not show, or the error a
     *     failure of GitHub's names.
     */
    ProjectFieldsRead fields(final IssueCall call, final References.Project project) {
        final Instant now = pace.clock().instant();
        synchronized (this) {
            final @Nullable FieldsAt last = fieldReads.get(name(call, project));
            if (last != null
                    && !now.isBefore(last.at())
                    && now.isBefore(last.at().plus(SHARED_FOR))) {
                return last.read();
            }
        }
        return fieldsAnew(call, project);
    }

    /**
     * Returns when the fields {@link #fields} answers were read; now when none are kept.
     *
     * @param call The call.
     * @param project The board.
     * @return The time.
     */
    Instant readAt(final IssueCall call, final References.Project project) {
        synchronized (this) {
            final @Nullable FieldsAt last = fieldReads.get(name(call, project));
            return last == null ? pace.clock().instant() : last.at();
        }
    }

    /**
     * Returns a board's fields as read within the running poll's look, reading them anew when it
     * read none: a poll reads them once, and no poll takes those of another, since no change of a
     * field or its options moves the board's time.
     *
     * @param call The call.
     * @param project The board.
     * @return Its fields.
     */
    private ProjectFieldsRead fieldsOfThisLook(
            final IssueCall call, final References.Project project) {
        final @Nullable Object look = Pace.openLook();
        if (look != null) {
            synchronized (this) {
                final @Nullable FieldsAt last = fieldReads.get(name(call, project));
                if (last != null && last.look() == look) {
                    return last.read();
                }
            }
        }
        return fieldsAnew(call, project);
    }

    /**
     * Reads a board's fields from GitHub and keeps them for the reads after.
     *
     * @param call The call.
     * @param project The board.
     * @return Its fields.
     */
    ProjectFieldsRead fieldsAnew(final IssueCall call, final References.Project project) {
        final Instant now = pace.clock().instant();
        final ProjectFieldsRead read = ProjectFieldsRead.read(call, project, pace);
        synchronized (this) {
            fieldReads.put(name(call, project), new FieldsAt(read, now, Pace.openLook()));
        }
        return read;
    }

    /**
     * Digests a project's fields and its time: every name, kind, id and option, in order.
     *
     * @param read The fields.
     * @return The digest.
     */
    static byte[] fieldsDigest(final ProjectFieldsRead read) {
        return digest(read, true);
    }

    /**
     * Digests a project's fields without its time, so a token's digest says whether the fields
     * changed while the time it carries beside it says whether anything did.
     *
     * @param read The fields.
     * @return The digest.
     */
    static byte[] structureDigest(final ProjectFieldsRead read) {
        return digest(read, false);
    }

    private static byte[] digest(final ProjectFieldsRead read, final boolean withTime) {
        final MessageDigest digest = sha256();
        if (withTime) {
            add(digest, read.updatedAt().toString());
        }
        read.fields()
                .forEach(
                        (name, field) -> {
                            add(digest, name);
                            add(digest, field.id());
                            add(digest, Long.toString(field.databaseId()));
                            add(digest, field.dataType());
                            add(digest, Integer.toString(field.options().size()));
                            field.options()
                                    .forEach(
                                            (option, id) -> {
                                                add(digest, option);
                                                add(digest, id);
                                            });
                        });
        return digest.digest();
    }

    /**
     * What a board token of this credential and scope says of the read it came from.
     *
     * @param readAt When the token's read looked at the board's fields.
     */
    record Since(Instant readAt) {}

    /**
     * Reads a board token given back for a delta: one of this adapter's board form, made for this
     * credential and scope, from fields as they are now, and not of the future.
     *
     * @param call The call.
     * @param key What is read.
     * @param since The token.
     * @param look The board's fields as just read.
     * @return What it says, or null when it is no token to answer a delta from.
     */
    @Nullable Since since(
            final IssueCall call, final Key key, final String since, final ProjectFieldsRead look) {
        if (since.length() > MOST_TOKEN_LENGTH) {
            return null;
        }
        final @Nullable BoardMark mark = boardMark(since);
        if (mark == null
                || !Arrays.equals(mark.scope(), scopeDigest(key))
                || !Arrays.equals(mark.holder(), stableHolder(call.token()))
                || !Arrays.equals(mark.fields(), Arrays.copyOf(structureDigest(look), FIELDS))
                || future(call, mark.readAt())) {
            return null;
        }
        return new Since(Instant.ofEpochSecond(mark.readAt()));
    }

    /** Whether a change of GitHub's had settled when it was read. */
    static boolean settled(final Instant changed, final Instant readAt) {
        return !changed.plus(SETTLING).isAfter(readAt);
    }

    private byte[] listMark(
            final IssueCall call,
            final Key key,
            final List<Issue> issues,
            final byte @Nullable [] held,
            final ProjectFieldsRead board,
            final Instant readAt,
            final byte[] nonce) {
        final ByteBuffer bytes = ByteBuffer.allocate(LIST_BYTES);
        bytes.put(listHolder(call.token()));
        bytes.put(listScope(key));
        bytes.put(issuesDigest(issues));
        bytes.putInt((int) newest(issues));
        bytes.put(held == null ? new byte[LIST_SHORT] : held);
        bytes.putInt((int) board.updatedAt().getEpochSecond());
        bytes.put(
                (byte)
                        ((settled(board.updatedAt(), readAt) ? SETTLED_FLAG : 0)
                                | (held == null ? 0 : HELD_FLAG)));
        bytes.put(nonce);
        return bytes.array();
    }

    /**
     * The first bytes of the digest of which open issues the board holds, or null when the board's
     * issues are not at hand.
     */
    private static byte @Nullable [] heldDigest(
            final List<String> open, final @Nullable Set<String> onBoard) {
        if (onBoard == null) {
            return null;
        }
        final Set<String> held = new TreeSet<>();
        for (final String id : open) {
            if (onBoard.contains(id)) {
                held.add(id);
            }
        }
        final MessageDigest digest = sha256();
        held.forEach(id -> add(digest, id));
        return Arrays.copyOf(digest.digest(), LIST_SHORT);
    }

    private static List<String> ids(final List<Issue> issues) {
        final List<String> ids = new ArrayList<>();
        issues.forEach(issue -> ids.add(issue.nodeId()));
        return List.copyOf(ids);
    }

    private static @Nullable BoardMark boardMark(final String token) {
        final byte @Nullable [] raw = decode(token, BOARD_FORM, BOARD_BYTES);
        if (raw == null) {
            return null;
        }
        final ByteBuffer bytes = ByteBuffer.wrap(raw);
        final long updated = Integer.toUnsignedLong(bytes.getInt());
        final byte[] fields = take(bytes, FIELDS);
        final byte[] scope = take(bytes, SHORT);
        final byte[] holder = take(bytes, SHORT);
        final byte flags = bytes.get();
        final long readAt = Integer.toUnsignedLong(bytes.getInt());
        return flags == 0 || flags == 1
                ? new BoardMark(updated, fields, scope, holder, flags == 1, readAt)
                : null;
    }

    private static @Nullable ListMark listMark(final String token) {
        final byte @Nullable [] raw = decode(token, LIST_FORM, LIST_BYTES);
        if (raw == null) {
            return null;
        }
        final ByteBuffer bytes = ByteBuffer.wrap(raw);
        final byte[] holder = take(bytes, LIST_SHORT);
        final byte[] scope = take(bytes, LIST_SHORT);
        final byte[] issues = take(bytes, SHORT);
        final long newest = Integer.toUnsignedLong(bytes.getInt());
        final byte[] held = take(bytes, LIST_SHORT);
        final long board = Integer.toUnsignedLong(bytes.getInt());
        final byte flags = bytes.get();
        final byte[] nonce = take(bytes, LIST_SHORT);
        return (flags & ~(SETTLED_FLAG | HELD_FLAG)) == 0
                ? new ListMark(
                        holder,
                        scope,
                        issues,
                        newest,
                        held,
                        board,
                        (flags & SETTLED_FLAG) != 0,
                        (flags & HELD_FLAG) != 0,
                        nonce)
                : null;
    }

    /** The token's bytes, or null for a token not of the form or not of its length. */
    private static byte @Nullable [] decode(
            final String token, final String form, final int length) {
        if (!token.startsWith(form)) {
            return null;
        }
        final byte[] raw;
        try {
            raw = Base64.getUrlDecoder().decode(token.substring(form.length()));
        } catch (final IllegalArgumentException e) {
            // A token this adapter never gave is changed, never an error.
            return null;
        }
        return raw.length == length ? raw : null;
    }

    private static byte[] take(final ByteBuffer bytes, final int length) {
        final byte[] taken = new byte[length];
        bytes.get(taken);
        return taken;
    }

    private static String encode(final byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    /** Whether a time a token carries lies later than now allows, as only a made-up one can. */
    private boolean future(final IssueCall call, final long epochSecond) {
        return Instant.ofEpochSecond(epochSecond).isAfter(pace.clock().instant().plus(SETTLING));
    }

    /** A token kept nowhere and of no form, changed at every look. */
    private String unfollowed() {
        final byte[] bytes = new byte[LIST_SHORT];
        random.nextBytes(bytes);
        return "x_" + encode(bytes);
    }

    /** Keeps a list token's pages and ids in its file, when there are files. */
    private void keep(final String name, final List<PageTag> pages, final List<String> ids) {
        final @Nullable ListMarkFiles kept = files;
        if (kept != null) {
            kept.store(
                    name,
                    pages.stream()
                            .map(
                                    page ->
                                            new ListMarkFiles.Page(
                                                    page.at(),
                                                    page.etag(),
                                                    page.next(),
                                                    page.full()))
                            .toList(),
                    ids);
        }
    }

    /** A list token's pages and ids from its file, held for this key from now on; or null. */
    private @Nullable Marked kept(final Key key, final String name) {
        final @Nullable ListMarkFiles kept = files;
        final ListMarkFiles.@Nullable Kept loaded = kept == null ? null : kept.load(name);
        if (loaded == null) {
            return null;
        }
        final Marked marked =
                new Marked(
                        key,
                        loaded.pages().stream()
                                .map(
                                        page ->
                                                new PageTag(
                                                        page.at(),
                                                        page.etag(),
                                                        page.next(),
                                                        page.full()))
                                .toList(),
                        loaded.ids());
        synchronized (this) {
            tokens.put(name, marked);
        }
        return marked;
    }

    private static String nonceName(final byte[] nonce) {
        return HexFormat.of().formatHex(nonce);
    }

    /** Keeps a failure fallen back from; a spent rate limit is the caller's to answer instead. */
    private void fallBack(final RuntimeException failure) {
        // A look GitHub did not answer is an error to the caller, never a change to walk for.
        if (failure instanceof ForgeIssuesRefused refused
                && (refused.reason() == ForgeIssuesRefused.Reason.RATE_LIMITED
                        || refused.reason() == ForgeIssuesRefused.Reason.UNREACHABLE)) {
            throw refused;
        }
        if (failure instanceof GitHubException e
                && (e.kind() == FailureKind.UNAVAILABLE || e.kind() == FailureKind.MALFORMED)) {
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
        }
        fellBack = failure;
    }

    /** What a key is followed by; null when GitHub's reads cannot cover it. */
    private static @Nullable Followed followed(final Key key) {
        try {
            if (BoardSide.BOARD.name().equalsIgnoreCase(key.which())) {
                final References.Project project = References.project(key.scope());
                return project.user() ? null : new Followed(project, null);
            }
            if (BoardSide.UNLISTED.name().equalsIgnoreCase(key.which()) && !key.board().isEmpty()) {
                final References.Project project = References.project(key.board());
                return project.user()
                        ? null
                        : new Followed(project, References.repository(key.scope()));
            }
            return null;
        } catch (final ForgeIssuesRefused e) {
            // A scope that names nothing is the read's to refuse; its token is never unchanged.
            return null;
        }
    }

    /** A repository's open issues, paged by number. */
    private Asker issues(final References.Repository repository) {
        return (call, at, etag) -> {
            final int number = at == null ? 1 : Integer.parseInt(at);
            final Conditional<Page<Issue>> answer =
                    pace.read(
                            call,
                            () ->
                                    call.rest()
                                            .issuesIfChanged(
                                                    call.token(),
                                                    repository.owner(),
                                                    repository.name(),
                                                    "open",
                                                    null,
                                                    null,
                                                    number,
                                                    PAGE_SIZE,
                                                    etag));
            final Page<Issue> page = answer.value();
            final List<Issue> issues = new ArrayList<>();
            if (page != null) {
                for (final Issue issue : page.items()) {
                    if (issue.pullRequest() == null && issue.nodeId() != null) {
                        // GitHub lists pull requests among a repository's issues.
                        issues.add(issue);
                    }
                }
            }
            return new Answer(
                    answer.changed(),
                    answer.etag(),
                    page != null && page.more() ? String.valueOf(number + 1) : null,
                    page != null && page.items().size() >= PAGE_SIZE,
                    List.copyOf(issues));
        };
    }

    /**
     * Asks each page of a list in turn, each with the tag its place had.
     *
     * @param stop Whether to stop at the first change, as a look does that only answers whether.
     */
    private Walked walk(
            final IssueCall call,
            final Asker source,
            final List<PageTag> before,
            final boolean stop) {
        final List<PageTag> pages = new ArrayList<>();
        final List<Issue> issues = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        final List<java.util.concurrent.@Nullable Future<Answer>> asked =
                stop && before.size() > 1 ? askedAtOnce(call, source, before) : List.of();
        boolean changed = false;
        @Nullable String at = null;
        for (int index = 0; index < MOST_PAGES; index++) {
            final @Nullable PageTag known =
                    index < before.size() && Objects.equals(before.get(index).at(), at)
                            ? before.get(index)
                            : null;
            final @Nullable String knownTag = known == null ? null : known.etag();
            final boolean whole = asksWhole(known);
            final @Nullable String sent = whole ? null : knownTag;
            final java.util.concurrent.@Nullable Future<Answer> early =
                    known != null && index < asked.size() ? asked.get(index) : null;
            final Answer answer = early != null ? answer(early) : source.ask(call, at, sent);
            final @Nullable String tag = answer.etag();
            final PageTag now;
            if (!answer.changed()) {
                if (known == null) {
                    // A 304 to a page never answered says nothing of where the next one starts.
                    pages.add(new PageTag(at, null, null, false));
                    return new Walked(pages, true, false, issues);
                }
                // A 304 that names no tag keeps the one sent.
                now = new PageTag(at, tag == null ? knownTag : tag, known.next(), known.full());
            } else {
                now = new PageTag(at, tag, answer.next(), answer.full());
                issues.addAll(answer.issues());
                final boolean same =
                        whole && answer.next() == null && tag != null && tag.equals(knownTag);
                changed |= !same;
            }
            pages.add(now);
            if (changed && stop) {
                return new Walked(pages, true, false, issues);
            }
            final String next = now.next();
            if (next == null) {
                return new Walked(pages, changed || pages.size() != before.size(), true, issues);
            }
            if (next.equals(at) || !seen.add(next)) {
                // A page leading back to one already asked would be asked forever.
                return new Walked(pages, true, false, issues);
            }
            at = next;
        }
        return new Walked(pages, true, false, issues);
    }

    /**
     * A full last page may have a page after it that its own tag never shows, so it is asked whole:
     * the same tag and no next page is no change.
     */
    private static boolean asksWhole(final @Nullable PageTag known) {
        return known != null && known.next() == null && known.full();
    }

    /**
     * Asks every kept page of a list at once, each with its tag, so a quiet list costs one
     * request's time rather than one per page; a page whose place moved is asked again in turn.
     */
    private List<java.util.concurrent.@Nullable Future<Answer>> askedAtOnce(
            final IssueCall call, final Asker source, final List<PageTag> before) {
        final List<java.util.concurrent.@Nullable Future<Answer>> futures = new ArrayList<>();
        for (final PageTag page : before) {
            final @Nullable String sent = asksWhole(page) ? null : page.etag();
            final java.util.concurrent.FutureTask<Answer> task =
                    new java.util.concurrent.FutureTask<>(
                            () -> {
                                pageSlots.acquire();
                                try {
                                    return source.ask(call, page.at(), sent);
                                } finally {
                                    pageSlots.release();
                                }
                            });
            Thread.ofVirtual().start(task);
            futures.add(task);
        }
        return futures;
    }

    /** The answer a page asked at once gave, or its failure as the ask in turn would throw it. */
    private static Answer answer(final java.util.concurrent.Future<Answer> asked) {
        try {
            return asked.get();
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            throw IssueCall.unreachable();
        } catch (final java.util.concurrent.ExecutionException e) {
            final Throwable cause = e.getCause();
            if (cause instanceof RuntimeException failure) {
                throw failure;
            }
            if (cause instanceof Error failure) {
                throw failure;
            }
            throw new IllegalStateException(cause);
        }
    }

    /** Digests which open issues a repository holds, in the order of their ids. */
    private static byte[] issuesDigest(final List<Issue> issues) {
        final Set<String> ids = new TreeSet<>();
        for (final Issue issue : issues) {
            ids.add(issue.nodeId());
        }
        final MessageDigest digest = sha256();
        ids.forEach(id -> add(digest, id));
        return Arrays.copyOf(digest.digest(), SHORT);
    }

    /** The newest time one of the issues changed, in epoch seconds; 0 for none. */
    private static long newest(final List<Issue> issues) {
        long newest = 0;
        for (final Issue issue : issues) {
            if (issue.updatedAt() != null) {
                newest = Math.max(newest, issue.updatedAt().toEpochSecond());
            }
        }
        return newest;
    }

    /** The first bytes of the digest of what a key reads, its credential left out. */
    private static byte[] scopeDigest(final Key key) {
        final MessageDigest digest = sha256();
        add(digest, key.web());
        add(digest, key.scope());
        add(digest, key.which());
        add(digest, key.board());
        return Arrays.copyOf(digest.digest(), SHORT);
    }

    private static byte[] listScope(final Key key) {
        return Arrays.copyOf(scopeDigest(key), LIST_SHORT);
    }

    private static byte[] listHolder(final String token) {
        return Arrays.copyOf(stableHolder(token), LIST_SHORT);
    }

    /**
     * The first bytes of an unsalted digest of the credential, the same in every process, so a
     * token says which credential took it without holding anything of it a reader could use.
     */
    static byte[] stableHolder(final String token) {
        final MessageDigest digest = sha256();
        add(digest, "porelo github adapter: the credential a change token was taken with");
        add(digest, token);
        return Arrays.copyOf(digest.digest(), SHORT);
    }

    /** Names a board as one token reads it, the token only by its salted digest. */
    private String name(final IssueCall call, final References.Project project) {
        return String.join(
                "\n",
                call.web(),
                holder(call.token()),
                project.owner(),
                Integer.toString(project.number()));
    }

    /**
     * The salted digest of a token, which names whose reads a key keeps and never the token.
     *
     * @param token The token lent.
     * @return Its digest.
     */
    String holder(final String token) {
        final MessageDigest digest = sha256();
        digest.update(salt);
        digest.update(token.getBytes(StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing from the runtime", e);
        }
    }

    private static void add(final MessageDigest digest, final String text) {
        final byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        // The length first, so no two lists of texts digest alike.
        digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.UTF_8));
        digest.update((byte) ':');
        digest.update(bytes);
    }

    /** A map that drops its least recently used entry beyond its size; used under the lock. */
    private static <K, V> Map<K, V> recent(final int most) {
        return new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(final Map.Entry<K, V> eldest) {
                return size() > most;
            }
        };
    }
}
