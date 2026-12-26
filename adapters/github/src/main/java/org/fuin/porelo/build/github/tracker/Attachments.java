package org.fuin.porelo.build.github.tracker;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.fuin.porelo.build.github.issues.IssueCall;
import org.fuin.porelo.build.github.issues.IssueFailures;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.issues.References;
import org.fuin.porelo.forge.github.AttachmentLink;
import org.fuin.porelo.forge.github.AttachmentType;
import org.fuin.porelo.forge.github.Delivery;
import org.fuin.porelo.forge.github.DownloadedAttachment;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.FullRepository;
import org.fuin.porelo.issues.api.AttachmentFiles;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.model.FetchedAttachment;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Schema;

/**
 * Uploads a file for an issue and downloads one its body links. Neither touches the cache, and
 * neither is sent twice: an upload whose answer was lost may stand, and a download may have written
 * a part.
 */
final class Attachments {

    /** The most bytes of each type an upload takes, and of an image fetched. */
    private static final long IMAGE = 10_000_000;

    /** The most bytes of any other file fetched, as GitHub's page takes them. */
    private static final long FILE = 25_000_000;

    private static final Pattern MEDIA_TYPE =
            Pattern.compile("[A-Za-z0-9!#$&^_.+-]{1,127}/[A-Za-z0-9!#$&^_.+-]{1,127}");

    /** What the board's schema says of them on github.com. */
    static final Schema.Attachment LIMITS =
            new Schema.Attachment(
                    sizes(),
                    IMAGE,
                    FILE,
                    Arrays.stream(AttachmentType.values())
                            .map(AttachmentType::contentType)
                            .filter(type -> type.startsWith("image/"))
                            .toList(),
                    AttachmentLink.BEGINNINGS,
                    "The file stays on GitHub and can still be opened by its link; in a public"
                            + " repository anyone with the link can open it.");

    private final IssueCall call;

    private final Pace pace;

    /**
     * Makes the transfers of one call.
     *
     * @param call The call, on github.com.
     * @param pace The adapter process's pace of GitHub's rate limit.
     */
    Attachments(final IssueCall call, final Pace pace) {
        this.call = call;
        this.pace = pace;
    }

    private static TreeMap<String, Long> sizes() {
        final TreeMap<String, Long> sizes = new TreeMap<>();
        for (final AttachmentType type : AttachmentType.values()) {
            sizes.put(type.contentType(), IMAGE);
        }
        return sizes;
    }

    /**
     * Uploads a file.
     *
     * @param issue The issue whose repository it is uploaded for.
     * @param file The file.
     * @param name Its name.
     * @param contentType Its media type.
     * @return Its address.
     */
    URI attach(final IssueRef issue, final Path file, final String name, final String contentType) {
        final AttachmentType type =
                AttachmentType.of(contentType)
                        .orElseThrow(
                                () ->
                                        invalid(
                                                "GitHub takes no attachment of this type, only "
                                                        + String.join(
                                                                ", ",
                                                                LIMITS.attach().keySet().stream()
                                                                        .sorted()
                                                                        .toList())));
        if (name.isEmpty() || !BodyLinks.name(name).equals(name)) {
            throw invalid("The attachment's name cannot be a file's name");
        }
        if (!type.fits(name)) {
            throw invalid(
                    "The attachment's name must end with "
                            + String.join(" or ", type.endings())
                            + " for its type");
        }
        final References.Issue where = References.issue(issue.value());
        try (AttachmentFiles.Sending sending =
                AttachmentFiles.open(
                        file, Objects.requireNonNull(LIMITS.attach().get(type.contentType())))) {
            final FullRepository repository = repository(where);
            try {
                return pace.write(
                                call,
                                () ->
                                        call.rest()
                                                .uploadAttachment(
                                                        call.token(),
                                                        repository.id(),
                                                        name,
                                                        type,
                                                        sending.content(),
                                                        sending.length()),
                                true)
                        .url();
            } catch (final GitHubException e) {
                if (e.kind() == FailureKind.REFUSED) {
                    throw refused("GitHub refused the attachment: " + words(e));
                }
                if (e.kind() == FailureKind.WRITE_OUTCOME_UNKNOWN
                        || e.kind() == FailureKind.UNAVAILABLE) {
                    throw new TrackerException(
                            new Failure.Unreachable(
                                    (e.delivery() == Delivery.NOT_SENT
                                                    ? "GitHub was not reached, so nothing was"
                                                            + " attached: "
                                                    : "GitHub's answer to the upload did not come,"
                                                            + " so whether the file was attached is"
                                                            + " unknown: ")
                                            + words(e)));
                }
                throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, true);
            } catch (final UncheckedIOException e) {
                throw invalid("The file to attach could not be read to its end");
            }
        }
    }

    /**
     * Downloads an attachment.
     *
     * @param issue The issue whose body links it.
     * @param address Its address.
     * @param into The file to make.
     * @param shown The issue's name for the caller.
     * @param held Whether the cached body of the issue links the address, so that a body of
     *     GitHub's without it lags.
     * @return What was written.
     */
    FetchedAttachment fetch(
            final IssueRef issue,
            final URI address,
            final Path into,
            final String shown,
            final Predicate<String> held) {
        final AttachmentLink link = AttachmentLink.of(address).orElseThrow(() -> notLinked(shown));
        final References.Issue where = References.issue(issue.value());
        final Instant until = pace.now().plus(Cache.WRITE_WINDOW);
        boolean asked = false;
        while (true) {
            final Optional<String> text = BodyLinks.text(body(where), address.toString());
            if (text.isPresent()) {
                if (link.onPage() && !asked) {
                    if (repository(where)._private()) {
                        throw refused(
                                "GitHub serves a file attached on its own page in a private"
                                        + " repository only to a signed-in browser; open it on GitHub.");
                    }
                    asked = true;
                }
                final Optional<FetchedAttachment> fetched =
                        download(where, address, into, text.get(), link);
                if (fetched.isPresent()) {
                    return fetched.get();
                }
            }
            final boolean linked = text.isPresent();
            // The cache may know a write that this read of GitHub's does not show yet.
            if (!held.test(address.toString())
                    || !pace.now().isBefore(until)
                    || !pace.pause(call)) {
                throw linked ? notShown(shown) : notLinked(shown);
            }
        }
    }

    /** Downloads once; nothing when GitHub's rendered body does not show the link. */
    private Optional<FetchedAttachment> download(
            final References.Issue where,
            final URI address,
            final Path into,
            final String text,
            final AttachmentLink link) {
        try (AttachmentFiles.Receiving receiving =
                AttachmentFiles.create(into, Math.max(IMAGE, FILE))) {
            final DownloadedAttachment answer;
            try {
                answer =
                        pace.once(
                                call,
                                () ->
                                        call.rest()
                                                .downloadAttachment(
                                                        call.token(),
                                                        where.owner(),
                                                        where.repository(),
                                                        where.number(),
                                                        address,
                                                        receiving));
            } catch (final GitHubException e) {
                switch (e.kind()) {
                    case ATTACHMENT_NOT_SHOWN -> {
                        return Optional.empty();
                    }
                    case NOT_FOUND ->
                            throw new TrackerException(
                                    new Failure.NotFound(
                                            "attachment", "GitHub does not hold the attachment"));
                    case REFUSED -> throw refused("GitHub refused the attachment: " + words(e));
                    default ->
                            throw IssueFailures.of(
                                    e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, false);
                }
            } catch (final UncheckedIOException e) {
                // The file's own failure, never taken for a caller that is gone.
                throw receiving.refused(Objects.requireNonNull(e.getCause()));
            }
            final String type = type(answer.contentType());
            if (LIMITS.images().contains(type) && receiving.written() > IMAGE) {
                throw invalid("The image holds more than " + IMAGE + " bytes");
            }
            final FetchedAttachment fetched =
                    new FetchedAttachment(
                            text.isEmpty() ? named(address, link) : text,
                            type,
                            receiving.written());
            // Last, so that no failure leaves the file under its name.
            receiving.finished();
            return Optional.of(fetched);
        } catch (final IOException e) {
            throw new TrackerException(
                    new Failure.Internal(
                            "The attachment's file could not be closed: "
                                    + e.getClass().getSimpleName()));
        }
    }

    /** The media type alone, without parameters; the general one for an answer that names none. */
    private static String type(final String answered) {
        final int end = answered.indexOf(';');
        final String type =
                (end < 0 ? answered : answered.substring(0, end))
                        .strip()
                        .toLowerCase(java.util.Locale.ROOT);
        return MEDIA_TYPE.matcher(type).matches() ? type : "application/octet-stream";
    }

    /** The name in the address; for an address without one, its last part. */
    private static String named(final URI address, final AttachmentLink link) {
        final String path = address.getRawPath();
        final String last = path.substring(path.lastIndexOf('/') + 1);
        final String name = BodyLinks.name(link.name().orElse(last));
        return name.isEmpty() ? last : name;
    }

    private FullRepository repository(final References.Issue where) {
        try {
            return pace.read(
                    call,
                    () -> call.rest().repository(call.token(), where.owner(), where.repository()));
        } catch (final GitHubException e) {
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, false);
        }
    }

    private String body(final References.Issue where) {
        try {
            return Objects.requireNonNullElse(
                    pace.read(
                                    call,
                                    () ->
                                            call.rest()
                                                    .issue(
                                                            call.token(),
                                                            where.owner(),
                                                            where.repository(),
                                                            where.number()))
                            .body(),
                    "");
        } catch (final GitHubException e) {
            throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_ISSUE, false);
        }
    }

    private static TrackerException notLinked(final String issue) {
        return new TrackerException(
                new Failure.NotFound(
                        "attachment", "The body of " + issue + " links no such attachment"));
    }

    /**
     * GitHub gives an address to download only for a link its page shows as a picture or player.
     */
    private static TrackerException notShown(final String issue) {
        return new TrackerException(
                new Failure.NotFound(
                        "attachment",
                        "The body of "
                                + issue
                                + " links the attachment, but GitHub's page does not show it there,"
                                + " so it cannot be fetched; a video's link must stand alone in its"
                                + " paragraph, an image's must be an image link"));
    }

    /** What GitHub or the client said, without the token. */
    private String words(final GitHubException failure) {
        return Failures.clean(String.valueOf(failure.getMessage()), call.token());
    }

    private static TrackerException invalid(final String message) {
        return new TrackerException(new Failure.Invalid(null, message));
    }

    private static TrackerException refused(final String message) {
        return new TrackerException(new Failure.Refused(null, message));
    }
}
