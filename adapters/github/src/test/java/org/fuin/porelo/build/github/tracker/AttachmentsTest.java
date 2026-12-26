package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.fuin.porelo.build.github.tracker.TrackerScene.ORG;
import static org.fuin.porelo.build.github.tracker.TrackerScene.REPOSITORY;
import static org.fuin.porelo.build.github.tracker.TrackerScene.TOKEN;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.github.issues.Pace;
import org.fuin.porelo.build.github.tracker.TrackerScene.Built;
import org.fuin.porelo.forge.github.AttachmentType;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.model.FullRepository;
import org.fuin.porelo.forge.github.model.Issue;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.TrackerException;
import org.fuin.porelo.issues.api.model.FetchedAttachment;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.view.View;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * A file attached to an issue on GitHub and an attachment fetched from one: what is refused before
 * GitHub is asked, what is never sent twice, and that a fetch that fails leaves no file.
 */
@DisabledOnOs(
        value = OS.WINDOWS,
        disabledReason = "boards are not served there: their copy needs file modes")
class AttachmentsTest {

    private static final IssueRef ISSUE = new IssueRef("app#1");

    private static final String IMAGE =
            "https://github.com/user-attachments/assets/0f8fad5b-d9cb-469f-a165-70867728950e";

    private static final String ZIP = "https://github.com/user-attachments/files/17/a%20b.zip";

    @TempDir Path copies;

    @TempDir Path files;

    private TrackerScene scene;

    private Path into;

    @BeforeEach
    void anIssue() throws IOException {
        scene = new TrackerScene(copies);
        into = files.toRealPath().resolve("fetched");
        repository(false);
    }

    private void repository(final boolean hidden) {
        scene.rest.models.put(
                REPOSITORY,
                Models.of(
                        FullRepository.class,
                        "id",
                        77L,
                        "fullName",
                        REPOSITORY,
                        "_private",
                        hidden));
    }

    private void body(final String body) {
        scene.rest.issuesHeld.put(REPOSITORY + "#1", Models.of(Issue.class, "body", body));
    }

    private Path file(final String name) throws IOException {
        return Files.writeString(files.toRealPath().resolve(name), "content");
    }

    private static Failure failure(final ThrowingCallable call) {
        final List<Failure> failures = new ArrayList<>();
        assertThatThrownBy(call)
                .isInstanceOfSatisfying(
                        TrackerException.class, thrown -> failures.add(thrown.failure()));
        return failures.getFirst();
    }

    @Test
    void aFileIsUploadedForTheIssuesRepositoryAndItsAddressAnswered() throws IOException {
        // Harm: a file of a private issue is uploaded where others may read it.
        scene.rest.uploaded = URI.create(IMAGE);

        final URI address = scene.tracker.attach(ISSUE, file("a.png"), "A.PNG", "image/PNG");

        assertThat(address).as("the attachment's address").isEqualTo(URI.create(IMAGE));
        assertThat(scene.rest.uploads)
                .as("the one upload")
                .singleElement()
                .satisfies(
                        sent -> {
                            assertThat(sent.repository()).isEqualTo(77L);
                            assertThat(sent.name()).isEqualTo("A.PNG");
                            assertThat(sent.type()).isEqualTo(AttachmentType.PNG);
                            assertThat(sent.bytes()).asString().isEqualTo("content");
                        });
    }

    @Test
    void aTypeOrNameGitHubDoesNotTakeIsRefusedBeforeItIsAsked() throws IOException {
        // Harm: a file is sent out although it can never be attached.
        final Path file = file("a.zip");

        assertThat(failure(() -> scene.tracker.attach(ISSUE, file, "a.zip", "application/zip")))
                .isInstanceOfSatisfying(
                        Failure.Invalid.class,
                        invalid ->
                                assertThat(invalid.message())
                                        .as("the types taken")
                                        .contains(
                                                "image/gif, image/jpeg, image/png, image/svg+xml,"
                                                        + " video/mp4"));
        for (final String name : List.of("a.zip", "a\n.png", "../a.png", "")) {
            assertThat(failure(() -> scene.tracker.attach(ISSUE, file, name, "image/png")))
                    .as("the name %s", name)
                    .isInstanceOf(Failure.Invalid.class);
        }
        assertThat(scene.rest.calls).as("requests to GitHub").isEmpty();
    }

    @Test
    void anUploadWhoseAnswerIsLostIsSentOnceAndSaidToBeUnknown() throws IOException {
        // Harm: a file nobody can delete is uploaded twice.
        for (final FailureKind lost :
                List.of(FailureKind.WRITE_OUTCOME_UNKNOWN, FailureKind.UNAVAILABLE)) {
            scene.rest.uploads.clear();
            scene.rest.failing.put("uploadAttachment", GitHubException.of(lost, "no answer", null));

            assertThat(
                            failure(
                                    () ->
                                            scene.tracker.attach(
                                                    ISSUE, file("a.png"), "a.png", "image/png")))
                    .as("an upload that ends as %s", lost)
                    .isInstanceOfSatisfying(
                            Failure.Unreachable.class,
                            failure -> assertThat(failure.message()).contains("is unknown"));
            assertThat(scene.rest.uploads).as("uploads sent").hasSize(1);
        }
    }

    @Test
    void aLinkedAttachmentIsFetchedIntoTheFileNamed() throws IOException {
        // Harm: a caller gets another file, or a name or type that is not the file's.
        body("Look: ![plan.png](" + IMAGE + ")");
        scene.rest.served = "bytes".getBytes(StandardCharsets.UTF_8);
        scene.rest.servedType = "image/png; charset=binary";

        assertThat(scene.tracker.fetch(ISSUE, URI.create(IMAGE), into))
                .isEqualTo(new FetchedAttachment("plan.png", "image/png", 5));
        assertThat(into).hasContent("bytes");
    }

    @Test
    void anAddressTheBodyDoesNotLinkIsNeverDownloaded() {
        // Harm: a caller reads any attachment the token can reach, or any address at all.
        body("`" + IMAGE + "` <!-- " + ZIP + " -->");
        for (final String address : List.of(IMAGE, ZIP)) {
            assertThat(failure(() -> scene.tracker.fetch(ISSUE, URI.create(address), into)))
                    .as("the address %s", address)
                    .isInstanceOf(Failure.NotFound.class);
        }
        scene.rest.calls.clear();
        for (final String address :
                List.of(
                        IMAGE + "?a=b",
                        IMAGE + "#a",
                        IMAGE.replace("github.com", "github.com.example"),
                        IMAGE.replace("https", "http"))) {
            body("![a](" + address + ")");
            assertThat(failure(() -> scene.tracker.fetch(ISSUE, URI.create(address), into)))
                    .as("the address %s", address)
                    .isInstanceOf(Failure.NotFound.class);
        }
        assertThat(scene.rest.calls).as("requests for an address of no attachment").isEmpty();
        assertThat(into).doesNotExist();
    }

    @Test
    void aFileAttachedOnThePageIsFetchedFromAPublicRepositoryAlone() {
        // Harm: a person is told that a file is gone which only GitHub's page gives out.
        body("[a b.zip](" + ZIP + ")");
        scene.rest.servedType = "application/zip";

        assertThat(scene.tracker.fetch(ISSUE, URI.create(ZIP), into))
                .as("the file of a public repository")
                .isEqualTo(new FetchedAttachment("a b.zip", "application/zip", 0));

        repository(true);
        scene.rest.calls.clear();
        assertThat(
                        failure(
                                () ->
                                        scene.tracker.fetch(
                                                ISSUE, URI.create(ZIP), into.resolveSibling("b"))))
                .as("the file of a private repository")
                .isInstanceOfSatisfying(
                        Failure.Refused.class,
                        refused -> assertThat(refused.message()).contains("open it on GitHub"));
        assertThat(scene.rest.calls("downloadAttachment")).as("downloads").isEmpty();
    }

    @Test
    void aNameWithAPercentSignIsKeptAndItsFileIsNoFailure() {
        // Harm: a call that failed leaves the file under its name, or the name is another one.
        final String address = "https://github.com/user-attachments/files/17/100%25.txt";
        body(address);

        assertThat(scene.tracker.fetch(ISSUE, URI.create(address), into).name())
                .isEqualTo("100%.txt");
        assertThat(into).exists();
    }

    @Test
    void aFileOverTheLargestLimitIsStoppedWhileItComes() {
        // Harm: a stranger's file fills the disk.
        body("[a b.zip](" + ZIP + ")");
        scene.rest.served = new byte[25_000_001];

        assertThat(failure(() -> scene.tracker.fetch(ISSUE, URI.create(ZIP), into)))
                .isInstanceOf(Failure.Invalid.class);
        assertThat(files).as("the folder of the file").isEmptyDirectory();
    }

    @Test
    void aLinkJustWrittenIsLookedForAgainWhenTheCacheHoldsIt() {
        // Harm: a file attached a moment ago is said not to exist.
        final Built built = new Built(1);
        built.body = "![a.png](" + IMAGE + ")";
        scene.onBoard(built);
        final Waits waits = new Waits();
        final GitHubIssueTracker tracker = scene.paced(waits.pace());
        tracker.read(new View.WholeBoard());
        body("Body");
        waits.onWait = () -> body(built.body);

        assertThat(tracker.fetch(ISSUE, URI.create(IMAGE), into).name()).isEqualTo("a.png");

        scene.rest.failing.put(
                "downloadAttachment",
                GitHubException.of(FailureKind.ATTACHMENT_NOT_SHOWN, "not shown", null));
        final Instant from = waits.now;
        assertThat(failure(() -> tracker.fetch(ISSUE, URI.create(IMAGE), into.resolveSibling("b"))))
                .as("a link GitHub's page never shows")
                .isInstanceOf(Failure.NotFound.class);
        assertThat(Duration.between(from, waits.now))
                .as("how long it was looked for")
                .isBetween(Duration.ofSeconds(50), Duration.ofSeconds(70));
        assertThat(into.resolveSibling("b")).doesNotExist();
    }

    @Test
    void aLinkTheCacheDoesNotHoldIsNotLookedForAgain() {
        // Harm: every wrong address holds its caller for a minute.
        scene.onBoard(new Built(1));
        final Waits waits = new Waits();
        final GitHubIssueTracker tracker = scene.paced(waits.pace());
        tracker.read(new View.WholeBoard());
        final Instant from = waits.now;
        body("Body");

        assertThat(failure(() -> tracker.fetch(ISSUE, URI.create(IMAGE), into)))
                .isInstanceOf(Failure.NotFound.class);
        assertThat(waits.now).as("the time it waited until").isEqualTo(from);
    }

    @Test
    void aDownloadThatBreaksOffLeavesNoFileAndIsAskedOnce() {
        // Harm: a part of a file is taken for the whole, or two answers are written into one file.
        body("![a](" + IMAGE + ")");
        scene.rest.served = new byte[100];
        scene.rest.breakingOff = GitHubException.of(FailureKind.UNAVAILABLE, "gone", null);

        assertThat(failure(() -> scene.tracker.fetch(ISSUE, URI.create(IMAGE), into)))
                .isInstanceOf(Failure.Unreachable.class);
        assertThat(files).as("the folder of the file").isEmptyDirectory();
        assertThat(scene.rest.calls("downloadAttachment")).as("downloads").hasSize(1);
    }

    @Test
    void anImageOverItsLimitLeavesNoFile() {
        // Harm: a caller that was told how large an image gets reads one larger.
        body("![a](" + IMAGE + ")");
        scene.rest.served = new byte[10_000_001];
        scene.rest.servedType = "image/png";

        assertThat(failure(() -> scene.tracker.fetch(ISSUE, URI.create(IMAGE), into)))
                .isInstanceOf(Failure.Invalid.class);
        assertThat(files).as("the folder of the file").isEmptyDirectory();
    }

    @Test
    void aFailureNeverCarriesTheToken() throws IOException {
        // Harm: the token reaches a person's window or a log.
        final GitHubException said =
                GitHubException.of(FailureKind.REFUSED, "refused " + TOKEN, null);
        scene.rest.failing.put("uploadAttachment", said);
        scene.rest.failing.put("downloadAttachment", said);
        body("![a](" + IMAGE + ")");

        assertThat(
                        failure(
                                        () ->
                                                scene.tracker.attach(
                                                        ISSUE, file("a.png"), "a.png", "image/png"))
                                .message())
                .contains("refused")
                .doesNotContain(TOKEN);
        assertThat(failure(() -> scene.tracker.fetch(ISSUE, URI.create(IMAGE), into)).message())
                .contains("refused")
                .doesNotContain(TOKEN);
    }

    @Test
    void anotherInstanceTakesNoAttachmentsAndIsNotAsked() throws IOException {
        // Harm: an instance's token is sent to github.com's hosts.
        final String web = "https://github.example/";
        final TrackerScene other =
                new TrackerScene(
                        copies.resolve("other"),
                        Duration.ofMinutes(5),
                        web,
                        TOKEN,
                        ORG,
                        new FakeGitHub(web),
                        null);
        final Path file = file("a.png");

        for (final ThrowingCallable call :
                List.<ThrowingCallable>of(
                        () -> other.tracker.attach(ISSUE, file, "a.png", "image/png"),
                        () -> other.tracker.fetch(ISSUE, URI.create(IMAGE), into))) {
            assertThatThrownBy(call).isInstanceOf(FunctionNotSupported.class);
        }
        assertThat(other.requests()).as("requests").isZero();
        other.tracker.read(new View.WholeBoard());
        scene.tracker.read(new View.WholeBoard());
        assertThat(other.tracker.read(new View.BoardSchema()).limits().attachment()).isNull();
        assertThat(scene.tracker.read(new View.BoardSchema()).limits().attachment())
                .as("what github.com takes")
                .isEqualTo(Attachments.LIMITS);
    }

    /** A clock that only a wait moves. */
    private static final class Waits extends Clock {

        Instant now = Instant.now();

        Runnable onWait = () -> {};

        Pace pace() {
            return new Pace(
                    this,
                    LimitFactors.DEFAULT,
                    time -> {
                        now = now.plus(time);
                        onWait.run();
                    });
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(final ZoneId zone) {
            return this;
        }
    }
}
