package org.fuin.porelo.issues.api;

import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.build.api.AdapterText;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.InstalledService;
import org.fuin.porelo.build.api.ReviewAccount;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * The client side of {@link IssuesProtocol#INTERFACE}: one installed issue tracker adapter, found
 * in the catalog by the issues service it offers, started on an owner-only socket and asked about
 * issues, as {@link IssuesReader} says.
 *
 * <p>Check, beyond what {@link InstalledService} makes: the adapter's describe holds its issues
 * service to {@link IssuesContract#ISSUES}, refused with a {@link BuildReaderException} and the
 * adapter ended otherwise. A call about a board ({@link #board}, {@link #boardIssues}, {@link
 * #boardWrite}) is sent only when the adapter's {@code gitAddresses} cover the instance it names:
 * the host of the lent {@code api}, and of the scope or board when one is an absolute address, is a
 * git address's host or lies below it. An adapter whose git address stands for any host ({@code
 * <host>}) covers every instance, and one of no git address is held to none. A blank {@code api},
 * or a call outside, is refused with {@link ForgeIssuesRefused#refused} before anything is sent and
 * the token lent to nobody.
 *
 * <p>Every write is sent once. A write whose answer never came, or whose connection broke with the
 * request out, is {@link ForgeIssuesRefused.Reason#WRITE_OUTCOME_UNKNOWN}: the caller reads before
 * it decides, and never sends the write again blindly. The token is lent in a call's parameters
 * alone and is in no message. An answer beyond the contract's bounds (a page of more than 100
 * issues or comments or more than 1 MiB of text, a text of more than 1 MiB, a cursor of more than
 * 256 characters) is the adapter's fault, refused as {@link BuildReaderException}.
 */
public final class InstalledIssuesReader extends InstalledService implements IssuesReader {

    private static final String SERVICE = IssuesContract.ISSUES.name();

    /**
     * Finds the adapter in the running account's catalog ({@link AdapterDirectory#account()}),
     * starts it and checks its describe.
     *
     * @param implementation The adapter's name, or {@code null} to take the only one offering the
     *     issues service.
     * @param socket Where it creates its socket; in an owner-only directory.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When the lookup refuses, the adapter does not start, or its
     *     describe does not hold the issues service to its contract.
     */
    public InstalledIssuesReader(
            final @Nullable String implementation, final Path socket, final LimitFactors limits) {
        this(implementation, AdapterDirectory.account(), socket, limits);
    }

    /**
     * Finds the adapter in the given catalog, starts it and checks its describe.
     *
     * @param implementation The adapter's name, or {@code null} to take the only one offering the
     *     issues service.
     * @param catalog Where the installed adapters are found.
     * @param socket Where it creates its socket; in an owner-only directory.
     * @param limits The factors its time limits follow.
     * @throws BuildReaderException When the lookup refuses, the adapter does not start, or its
     *     describe does not hold the issues service to its contract.
     */
    public InstalledIssuesReader(
            final @Nullable String implementation,
            final AdapterDirectory catalog,
            final Path socket,
            final LimitFactors limits) {
        super(SERVICE, implementation, catalog, socket, limits);
        try {
            description().checkedFor(SERVICE, List.of(IssuesContract.ISSUES));
        } catch (AdapterRefused ex) {
            close();
            throw new BuildReaderException(
                    "The adapter "
                            + implementation()
                            + " does not hold the "
                            + SERVICE
                            + " service to its contract: "
                            + AdapterText.shown(ex.getMessage(), null),
                    ex);
        }
    }

    @Override
    public TrackerIssue issue(final ForgeAccess access, final String reference) {
        requireServes("read");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("reference", IssuesProtocol.reference(reference));
        return issueOf(call(IssuesProtocol.ISSUE, parameters, access.token(), false));
    }

    @Override
    public TrackerIssue create(final ForgeAccess access, final String scope, final NewIssue issue) {
        requireServes("create");
        if (!IssuesProtocol.holds(issue)) {
            throw new IllegalArgumentException(
                    "An issue to create is beyond the contract's bounds or names no reference");
        }
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("issue", IssuesWire.newIssue(issue));
        return issueOf(call(IssuesProtocol.CREATE, parameters, access.token(), true));
    }

    @Override
    public TrackerIssue edit(
            final ForgeAccess access,
            final String reference,
            final IssueChanges changes,
            final String version) {
        requireServes("edit");
        if (!IssuesProtocol.holds(changes)) {
            throw new IllegalArgumentException(
                    "An edit's changes are beyond the contract's bounds or name no reference");
        }
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("reference", IssuesProtocol.reference(reference));
        parameters.put("changes", IssuesWire.changes(changes));
        parameters.put("version", version);
        return issueOf(call(IssuesProtocol.EDIT, parameters, access.token(), true));
    }

    @Override
    public IssueComment comment(
            final ForgeAccess access, final String reference, final String text) {
        requireServes("comment");
        if (!IssuesProtocol.fits(text)) {
            throw new IllegalArgumentException("A comment holds more than 1 MiB");
        }
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("reference", IssuesProtocol.reference(reference));
        parameters.put("text", text);
        final Map<String, Object> answer =
                call(IssuesProtocol.COMMENT, parameters, access.token(), true);
        return answered(
                "a comment",
                () ->
                        new IssueComment(
                                IssuesWire.text(answer, "id"),
                                IssuesWire.optionalText(answer, "url")));
    }

    @Override
    public CommentPage issueComments(
            final ForgeAccess access, final String reference, final @Nullable String cursor) {
        requireServes("comment");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("reference", IssuesProtocol.reference(reference));
        putCursor(parameters, "cursor", cursor);
        final Map<String, Object> answer =
                call(IssuesProtocol.COMMENTS, parameters, access.token(), false);
        final CommentPage page =
                answered(
                        "a page of comments",
                        () ->
                                new CommentPage(
                                        IssuesWire.each(answer, "comments", IssuesWire::comment),
                                        IssuesWire.optionalText(answer, "cursor")));
        long bytes = 0;
        for (final TrackerComment each : page.comments()) {
            bytes += each.body().getBytes(StandardCharsets.UTF_8).length;
        }
        bounded(bytes, page.cursor());
        return page;
    }

    @Override
    public IssuePage board(
            final ForgeAccess access,
            final String scope,
            final BoardSide which,
            final @Nullable String board,
            final @Nullable String cursor,
            final @Nullable String since) {
        requireServes("board");
        if (which == BoardSide.UNLISTED && board == null) {
            throw new IllegalArgumentException("An unlisted read names the board");
        }
        requireCovered(access, scope, which == BoardSide.UNLISTED ? board : null);
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("which", IssuesWire.wire(which));
        if (board != null && which == BoardSide.UNLISTED) {
            parameters.put("board", board);
        }
        putCursor(parameters, "cursor", cursor);
        putCursor(parameters, "since", since);
        final Map<String, Object> answer =
                call(IssuesProtocol.BOARD, parameters, access.token(), false);
        final IssuePage page =
                answered(
                        "a page of issues",
                        () ->
                                new IssuePage(
                                        IssuesWire.each(answer, "issues", IssuesWire::issue),
                                        IssuesWire.optionalText(answer, "cursor"),
                                        flag(answer, "unchanged"),
                                        flag(answer, "delta"),
                                        IssuesWire.texts(answer, "gone"),
                                        IssuesWire.optionalText(answer, "changes"),
                                        answer.get("fields") == null
                                                ? null
                                                : IssuesWire.each(
                                                        answer, "fields", IssuesWire::field)));
        long bytes = 0;
        for (final TrackerIssue each : page.issues()) {
            held(each);
            bytes += textBytes(each);
        }
        bounded(bytes, page.cursor());
        if (page.changes() != null && !IssuesProtocol.isCursor(page.changes())) {
            throw new BuildReaderException(
                    implementation() + " answered a change token beyond its bound");
        }
        return page;
    }

    /**
     * Reads one page of the open issues not on a board, of several repositories; function {@code
     * board}, method {@code Unlisted}. The scopes and tokens are checked before anything is sent.
     *
     * @param access The tracker's API and the token lent for this call.
     * @param board The board's scope.
     * @param scopes 1 to 50 distinct repository scopes.
     * @param since Each scope's change token; a scope absent for none.
     * @param cursor Where the page starts; {@code null} for the first.
     * @return The page.
     */
    @Override
    public UnlistedPage unlisted(
            final ForgeAccess access,
            final String board,
            final List<String> scopes,
            final Map<String, String> since,
            final @Nullable String cursor) {
        requireServes("board");
        if (scopes.isEmpty()
                || scopes.size() > IssuesProtocol.MAX_UNLISTED_SCOPES
                || new java.util.HashSet<>(scopes).size() != scopes.size()) {
            throw ForgeIssuesRefused.refused("scopes", null);
        }
        for (final Map.Entry<String, String> each : since.entrySet()) {
            if (!scopes.contains(each.getKey()) || !IssuesProtocol.isCursor(each.getValue())) {
                throw ForgeIssuesRefused.refused("since", null);
            }
        }
        for (final String scope : scopes) {
            requireCovered(access, scope, board);
        }
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("board", board);
        parameters.put("scopes", List.copyOf(scopes));
        parameters.put("since", new java.util.LinkedHashMap<>(since));
        putCursor(parameters, "cursor", cursor);
        final Map<String, Object> answer =
                call(IssuesProtocol.UNLISTED, parameters, access.token(), false);
        final UnlistedPage page =
                answered(
                        "a page of unlisted issues",
                        () ->
                                new UnlistedPage(
                                        IssuesWire.each(answer, "issues", IssuesWire::issue),
                                        IssuesWire.optionalText(answer, "cursor"),
                                        IssuesWire.each(
                                                answer, "lists", InstalledIssuesReader::list)));
        long bytes = 0;
        for (final TrackerIssue each : page.issues()) {
            held(each);
            bytes += textBytes(each);
        }
        bounded(bytes, page.cursor());
        if (page.cursor() == null) {
            if (page.lists().size() != scopes.size()) {
                throw new BuildReaderException(
                        implementation() + " answered lists other than the scopes asked");
            }
            for (int index = 0; index < scopes.size(); index++) {
                final UnlistedList list = page.lists().get(index);
                if (!list.scope().equals(scopes.get(index))
                        || list.changes() != null && !IssuesProtocol.isCursor(list.changes())) {
                    throw new BuildReaderException(
                            implementation() + " answered lists other than the scopes asked");
                }
            }
        }
        return page;
    }

    private static UnlistedList list(final @Nullable Object value) {
        if (!(value instanceof Map<?, ?> raw)) {
            throw new IllegalArgumentException("a list is no object");
        }
        @SuppressWarnings("unchecked")
        final Map<String, Object> in = (Map<String, Object>) raw;
        return new UnlistedList(
                IssuesWire.text(in, "scope"),
                flag(in, "unchanged"),
                flag(in, "delta"),
                IssuesWire.texts(in, "gone"),
                IssuesWire.optionalText(in, "changes"),
                IssuesWire.optionalText(in, "refused"));
    }

    /**
     * Reads issues of a scope's board by their references; function {@code board}, method {@code
     * BoardIssues}. The references are checked before anything is sent: 1 to {@link
     * IssuesProtocol#MAX_BOARD_ISSUES} of them, none repeated, each a reference as the contract
     * takes it.
     *
     * @param access The tracker's API and the token, lent for this call.
     * @param scope The board's scope.
     * @param references The issues, in the order asked.
     * @return The leading issues in the order asked, {@code null} where the tracker has no such
     *     issue; shorter than asked when the next issue would take the answer past 1 MiB.
     * @throws FunctionNotSupported When the adapter does not serve {@code board}; nothing is sent.
     * @throws ForgeIssuesRefused {@link ForgeIssuesRefused#refused} for the field {@code
     *     references} when their number is none of 1 to 100 or one is repeated, or for the field
     *     {@code api} or {@code scope} when the adapter's git addresses do not cover it; nothing is
     *     sent. Else when the tracker would not answer.
     * @throws IllegalArgumentException When a reference is none.
     * @throws BuildReaderException When the adapter failed or answered out of the contract's
     *     bounds, or more issues than asked or none.
     */
    @Override
    public List<@Nullable TrackerIssue> boardIssues(
            final ForgeAccess access, final String scope, final List<String> references) {
        requireServes("board");
        if (!IssuesProtocol.isBoardIssuesCount(references)) {
            throw ForgeIssuesRefused.refused("references", null);
        }
        for (final String each : references) {
            IssuesProtocol.reference(each);
        }
        requireCovered(access, scope, null);
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("references", List.copyOf(references));
        final Map<String, Object> answer =
                call(IssuesProtocol.BOARD_ISSUES, parameters, access.token(), false);
        final List<@Nullable TrackerIssue> issues =
                answered("a list of board issues", () -> IssuesWire.boardIssues(answer));
        if (issues.isEmpty() || issues.size() > references.size()) {
            throw new BuildReaderException(
                    implementation() + " answered another number of issues than references sent");
        }
        long bytes = 0;
        for (final @Nullable TrackerIssue each : issues) {
            if (each != null) {
                held(each);
                bytes += textBytes(each);
            }
        }
        bounded(bytes, null);
        return java.util.Collections.unmodifiableList(new ArrayList<>(issues));
    }

    @Override
    public List<BoardOutcome> boardWrite(
            final ForgeAccess access, final String scope, final List<BoardChange> changes) {
        requireServes("board");
        if (changes.size() > IssuesProtocol.MAX_BOARD_CHANGES) {
            throw new IllegalArgumentException(
                    "More than " + IssuesProtocol.MAX_BOARD_CHANGES + " board changes");
        }
        for (final BoardChange each : changes) {
            IssuesProtocol.reference(each.reference());
        }
        requireCovered(access, scope, null);
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        final List<Object> sent = new ArrayList<>();
        for (final BoardChange each : changes) {
            sent.add(IssuesWire.boardChange(each));
        }
        parameters.put("changes", sent);
        final Map<String, Object> answer =
                call(IssuesProtocol.BOARD_WRITE, parameters, access.token(), true);
        final List<BoardOutcome> outcomes =
                answered(
                        "the board's outcomes",
                        () -> IssuesWire.each(answer, "outcomes", IssuesWire::outcome));
        if (outcomes.size() != changes.size()) {
            throw new BuildReaderException(
                    implementation() + " answered another number of outcomes than changes sent");
        }
        for (int at = 0; at < outcomes.size(); at++) {
            if (!outcomes.get(at).reference().equals(changes.get(at).reference())) {
                throw new BuildReaderException(
                        implementation()
                                + " answered the outcomes in another order than the changes");
            }
        }
        return List.copyOf(outcomes);
    }

    @Override
    public List<IssueLabel> labels(final ForgeAccess access, final String scope) {
        requireServes("labels");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        final Map<String, Object> answer =
                call(IssuesProtocol.LABELS, parameters, access.token(), false);
        return List.copyOf(
                answered(
                        "a list of labels",
                        () -> IssuesWire.each(answer, "labels", IssuesWire::label)));
    }

    @Override
    public boolean addLabel(final ForgeAccess access, final String scope, final IssueLabel label) {
        requireServes("labels");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("label", IssuesWire.label(label));
        final Map<String, Object> answer =
                call(IssuesProtocol.ADD_LABEL, parameters, access.token(), true);
        if (!(answer.get("added") instanceof Boolean added)) {
            throw new BuildReaderException(implementation() + " answered no added label");
        }
        return added.booleanValue();
    }

    @Override
    public boolean deleteLabel(final ForgeAccess access, final String scope, final String name) {
        requireServes("label-edit");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("name", name);
        final Map<String, Object> answer =
                call(IssuesProtocol.DELETE_LABEL, parameters, access.token(), true);
        if (!(answer.get("deleted") instanceof Boolean deleted)) {
            throw new BuildReaderException(implementation() + " answered no deleted label");
        }
        return deleted.booleanValue();
    }

    @Override
    public @Nullable IssueLabel updateLabel(
            final ForgeAccess access,
            final String scope,
            final String name,
            final LabelChanges changes) {
        requireServes("label-edit");
        final Map<String, Object> parameters = parameters(access.api(), access.token());
        parameters.put("scope", scope);
        parameters.put("name", name);
        parameters.put("changes", IssuesWire.labelChanges(changes));
        final Map<String, Object> answer =
                call(IssuesProtocol.UPDATE_LABEL, parameters, access.token(), true);
        final Object label = answer.get("label");
        return label == null ? null : answered("a label", () -> IssuesWire.label(label));
    }

    @Override
    public ReviewAccount account(final ForgeAccess access) {
        requireServes("account");
        final Map<String, Object> answer =
                call(
                        IssuesProtocol.ACCOUNT,
                        parameters(access.api(), access.token()),
                        access.token(),
                        false);
        return answered(
                "an account",
                () ->
                        new ReviewAccount(
                                IssuesWire.text(answer, "id"), IssuesWire.text(answer, "login")));
    }

    /**
     * Asks how the tracker grants a token to a person's sign-in; function {@code sign-in}. No token
     * is lent: none exists yet.
     *
     * @param api The tracker's address.
     * @param clientId The client id the person's settings name, or {@code null}.
     * @return How the tracker grants a token.
     * @throws FunctionNotSupported When the adapter does not serve {@code sign-in}.
     * @throws ForgeIssuesRefused When the tracker would not answer.
     */
    @Override
    public SignInGrant signIn(final String api, final @Nullable String clientId) {
        requireServes("sign-in");
        final Map<String, Object> parameters = parameters(api, null);
        if (clientId != null) {
            parameters.put("clientId", clientId);
        }
        final Map<String, Object> answer = call(IssuesProtocol.SIGN_IN, parameters, null, false);
        return answered("a sign-in", () -> SignInGrant.of(answer));
    }

    /**
     * Refuses a board call whose instance the adapter's git addresses do not cover, before anything
     * is sent: the host of the lent {@code api}, and of each of the given texts that is an absolute
     * address, must be the host of a git address or lie below it. A blank {@code api} is refused; a
     * git address whose host is {@code <host>} covers any instance's host, as Adapter1 says, and an
     * adapter of no git address names no instance to hold the call to.
     */
    private void requireCovered(
            final ForgeAccess access, final String scope, final @Nullable String board) {
        if (access.api().isBlank()) {
            throw ForgeIssuesRefused.refused("api", null);
        }
        final List<String> addresses = description().gitAddresses();
        if (addresses.isEmpty() || addresses.stream().anyMatch(InstalledIssuesReader::anyHost)) {
            // An adapter of no git address names no instance to hold a board to, and one whose
            // address stands for any host covers every instance.
            return;
        }
        final List<String> hosts = new ArrayList<>();
        for (final String address : description().gitAddresses()) {
            final @Nullable String host = hostOf(address);
            if (host != null) {
                hosts.add(host);
            }
        }
        if (!covered(access.api(), hosts)) {
            throw ForgeIssuesRefused.refused("api", null);
        }
        if (scope.contains("://") && !covered(scope, hosts)) {
            throw ForgeIssuesRefused.refused("scope", null);
        }
        if (board != null && board.contains("://") && !covered(board, hosts)) {
            throw ForgeIssuesRefused.refused("scope", null);
        }
    }

    /** Adapter1's stand-in in a git address for any instance's host. */
    private static final String ANY_HOST = "<host>";

    /** Whether a git address's host is exactly Adapter1's stand-in for any instance's host. */
    private static boolean anyHost(final String address) {
        final int scheme = address.indexOf("://");
        if (scheme < 0) {
            return false;
        }
        String rest = address.substring(scheme + 3);
        final int path = rest.indexOf('/');
        rest = path < 0 ? rest : rest.substring(0, path);
        final int user = rest.lastIndexOf('@');
        return ANY_HOST.equals(user < 0 ? rest : rest.substring(user + 1));
    }

    private static boolean covered(final String address, final List<String> hosts) {
        final @Nullable String host = hostOf(address);
        return host != null
                && hosts.stream().anyMatch(each -> host.equals(each) || host.endsWith("." + each));
    }

    private static @Nullable String hostOf(final String address) {
        try {
            final String host = new URI(address).getHost();
            return host == null || host.isEmpty() ? null : host.toLowerCase(Locale.ROOT);
        } catch (URISyntaxException ex) {
            return null;
        }
    }

    private TrackerIssue issueOf(final Map<String, Object> answer) {
        return held(answered("an issue", () -> IssuesWire.issue(answer.get("issue"))));
    }

    /** An issue answered, if its text and every reference it names hold to the contract. */
    private TrackerIssue held(final TrackerIssue issue) {
        if (!IssuesProtocol.fits(issue.title(), issue.body())) {
            throw new BuildReaderException(implementation() + " answered an issue beyond 1 MiB");
        }
        if (!IssuesProtocol.holds(issue)) {
            throw new BuildReaderException(
                    implementation() + " answered an issue naming no reference");
        }
        return issue;
    }

    private void bounded(final long bytes, final @Nullable String cursor) {
        if (bytes > IssuesProtocol.MAX_TEXT_BYTES) {
            throw new BuildReaderException(implementation() + " answered a page beyond 1 MiB");
        }
        if (cursor != null && !IssuesProtocol.isCursor(cursor)) {
            throw new BuildReaderException(
                    implementation() + " answered a cursor beyond its bound");
        }
    }

    private static boolean flag(final Map<String, Object> answer, final String name) {
        if (!(answer.get(name) instanceof Boolean flag)) {
            throw new IllegalArgumentException(name + " is no boolean");
        }
        return flag.booleanValue();
    }

    private static long textBytes(final TrackerIssue issue) {
        return issue.body().getBytes(StandardCharsets.UTF_8).length
                + (long) issue.title().getBytes(StandardCharsets.UTF_8).length;
    }

    private static void putCursor(
            final Map<String, Object> parameters, final String name, final @Nullable String value) {
        if (value != null) {
            if (!IssuesProtocol.isCursor(value)) {
                throw new IllegalArgumentException(
                        "A " + name + " is plain text of 1 to 256 characters");
            }
            parameters.put(name, value);
        }
    }

    /** An answer of the wrong shape is the adapter's fault, never a refusal by the tracker. */
    private <T> T answered(final String what, final Supplier<T> read) {
        try {
            return read.get();
        } catch (IllegalArgumentException | NullPointerException ex) {
            throw new BuildReaderException(
                    implementation() + " answered something that is not " + what, ex);
        }
    }

    @Override
    protected RuntimeException outcomeUnknown() {
        return new ForgeIssuesRefused(ForgeIssuesRefused.Reason.WRITE_OUTCOME_UNKNOWN);
    }

    @Override
    protected @Nullable RuntimeException contractRefusal(
            final String errorName, final Map<String, Object> said, final @Nullable String token) {
        for (final ForgeIssuesRefused.Reason reason : ForgeIssuesRefused.Reason.values()) {
            if (IssuesProtocol.error(reason).equals(errorName)) {
                return switch (reason) {
                    case RATE_LIMITED ->
                            ForgeIssuesRefused.rateLimited(
                                    retryAfter(said),
                                    said.get("detail") instanceof String words
                                            ? IssuesProtocol.detail(words, token)
                                            : null);
                    case CONFLICT ->
                            ForgeIssuesRefused.conflict(
                                    plain(
                                            said.get("version"),
                                            IssuesProtocol.MAX_VERSION_CHARACTERS,
                                            "version",
                                            token));
                    case REFUSED ->
                            ForgeIssuesRefused.refused(
                                    plain(
                                            said.get("field"),
                                            IssuesProtocol.MAX_FIELD_CHARACTERS,
                                            "field",
                                            token),
                                    made(said.get("reference"), token));
                    default -> new ForgeIssuesRefused(reason);
                };
            }
        }
        return null;
    }

    /** When a refusing adapter said to ask again, in whole seconds; 0 when it said none. */
    private static long retryAfter(final Map<String, Object> said) {
        final Object given = said.get("retryAfter");
        if (given == null) {
            return 0;
        }
        return VarlinkNumbers.whole(given)
                .orElseThrow(
                        () -> new BuildReaderException("retryAfter is a whole number of seconds"));
    }

    /**
     * A refusal's text without the token and within its bound, as {@link AdapterText#shown} shows
     * it unchanged; else the answer is malformed.
     */
    private static String plain(
            final @Nullable Object given,
            final int most,
            final String what,
            final @Nullable String token) {
        if (given instanceof String text) {
            final String scrubbed = IssuesProtocol.scrubbed(text, token == null ? "" : token);
            if (IssuesProtocol.isPlain(scrubbed, most)
                    && scrubbed.equals(AdapterText.shown(scrubbed, token))) {
                return scrubbed;
            }
        }
        throw new BuildReaderException(what + " is plain text of at most " + most + " characters");
    }

    /** The reference a refused create made, absent or one as the contract takes it. */
    private static @Nullable String made(
            final @Nullable Object given, final @Nullable String token) {
        if (given == null) {
            return null;
        }
        if (given instanceof String text) {
            final String scrubbed = IssuesProtocol.scrubbed(text, token == null ? "" : token);
            if (IssuesProtocol.isReference(scrubbed)) {
                return scrubbed;
            }
        }
        throw new BuildReaderException("reference is no issue's reference");
    }
}
