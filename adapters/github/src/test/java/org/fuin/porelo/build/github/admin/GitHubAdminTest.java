package org.fuin.porelo.build.github.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.http.admin.AdminFailure;
import org.fuin.porelo.build.http.admin.DeployKeys;
import org.fuin.porelo.build.http.admin.InvalidArgument;
import org.fuin.porelo.build.http.admin.RepositoryMaker;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.DeployKey;
import org.fuin.porelo.forge.github.model.FullRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class GitHubAdminTest {

    private static final String API = "https://github.com/";
    private static final String TOKEN = "fixture-token-8c1f";
    private static final String REPO = "https://github.com/acme/widgets";
    private static final String KEY =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFixtureFixtureFixture1234 host";

    private static final String BLOB = "AAAAC3NzaC1lZDI1NTE5AAAAIFixtureFixtureFixture1234";

    private FakeGitHub github;
    private GitHubAdmin admin;

    @BeforeEach
    void setUp() {
        github = new FakeGitHub(API);
        github.guard.token = TOKEN;
        github.commitsOf.put("acme/widgets", List.of());
        admin = new GitHubAdmin(root -> github, Duration.ofSeconds(30), Clock.systemUTC());
    }

    private static DeployKey held(long id, String title, String key, boolean readOnly) {
        return Models.of(
                DeployKey.class, "id", id, "title", title, "key", key, "readOnly", readOnly);
    }

    private static GitHubException refused(int status) {
        return GitHubException.refused(status, "forge words ***");
    }

    private static GitHubException failing(FailureKind kind) {
        return GitHubException.of(kind, "forge words ***", Duration.ofSeconds(7));
    }

    @Test
    void listsEveryPageUntilAnEmptyOneEvenWhenTheForgeSaysNoMoreFollows() {
        github.deployKeyPages =
                page ->
                        switch (page) {
                            case 1 -> new Page<>(List.of(held(5, "a", KEY, true)), false);
                            case 2 ->
                                    new Page<>(
                                            List.of(held(6, "b", "ssh-rsa AAAAB3NzaC1yc2E", false)),
                                            false);
                            default -> new Page<>(List.of(), false);
                        };

        final var keys = admin.deployKeys(API, TOKEN, "git@github.com:acme/widgets.git");

        assertThat(keys)
                .extracting(k -> k.id() + ":" + k.title() + ":" + k.readOnly())
                .containsExactly("5:a:true", "6:b:false");
        assertThat(github.calls("deployKeys"))
                .extracting(c -> c.owner() + "/" + c.repo() + " " + c.arguments())
                .containsExactly(
                        "acme/widgets [1, 100]", "acme/widgets [2, 100]", "acme/widgets [3, 100]");
        assertThat(github.deadlines).isNotEmpty();
    }

    @Test
    void aListThatRepeatsAKeyIsFailedNotReadForever() {
        github.deployKeyPages = page -> new Page<>(List.of(held(5, "a", KEY, true)), true);

        assertThatThrownBy(() -> admin.deployKeys(API, TOKEN, REPO))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f -> assertThat(f.kind()).isEqualTo(AdminFailure.Kind.FAILED));
    }

    @Test
    void aListThatDoesNotEndIsFailedAtTheBound() {
        github.deployKeyPages =
                page -> new Page<>(List.of(held(page, "a", "k" + page, true)), true);

        assertThatThrownBy(() -> admin.deployKeys(API, TOKEN, REPO))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f -> assertThat(f.kind()).isEqualTo(AdminFailure.Kind.FAILED));
        assertThat(github.calls("deployKeys")).hasSize(20);
    }

    @Test
    void addsAKeyOnceAndAnswersItsId() {
        final DeployKeys.Added added = admin.addDeployKey(API, TOKEN, REPO, "host", KEY, true);

        assertThat(added).isEqualTo(new DeployKeys.Added("100", true));
        assertThat(github.calls("addDeployKey")).hasSize(1);
        assertThat(github.calls("addDeployKey").get(0).arguments()).containsExactly("host", true);
    }

    @Test
    void aKeyAlreadyThereUnderAnotherTitleAndCommentIsAnsweredNotAddedAgain() {
        github.deployKeyPages =
                page ->
                        new Page<>(
                                page > 1
                                        ? List.of()
                                        : List.of(
                                                held(
                                                        9,
                                                        "someone's",
                                                        KEY.replace(" host", " other"),
                                                        true)),
                                false);

        assertThat(admin.addDeployKey(API, TOKEN, REPO, "host", KEY, true))
                .isEqualTo(new DeployKeys.Added("9", false));
        assertThat(github.calls("addDeployKey")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theRequestCarriesTheReadOnlyFlagExactlyAsAsked(boolean readOnly) {
        admin.addDeployKey(API, TOKEN, REPO, "host", KEY, readOnly);

        assertThat(github.calls("addDeployKey").get(0).arguments())
                .containsExactly("host", readOnly);
    }

    @Test
    void aRefusedAddCarriesGitHubsStatusAndWords() throws Exception {
        github.failing.put("addDeployKey", refused(422));

        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, "host", KEY, true))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f -> {
                            assertThat(f.kind()).isEqualTo(AdminFailure.Kind.FAILED);
                            assertThat(f.getMessage()).contains("HTTP 422 (forge words ***)");
                        });
    }

    @Test
    void aRefusalThatRepeatsTheKeyIsAnsweredWithoutIt() {
        // Harm: a person's key in an answer.
        github.failing.put(
                "addDeployKey", GitHubException.refused(422, KEY + " is in use; " + BLOB));

        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, "host", KEY, true))
                .isInstanceOf(AdminFailure.class)
                .hasMessageContaining("HTTP 422 (*** is in use; ***)")
                .hasMessageNotContaining(BLOB);
    }

    @Test
    void aFailureWithoutAnAnswerHoldsTheAdaptersWordsAlone() {
        github.failing.put("deployKeys", failing(FailureKind.WRITE_OUTCOME_UNKNOWN));

        assertThatThrownBy(() -> admin.deployKeys(API, TOKEN, REPO))
                .isInstanceOf(AdminFailure.class)
                .hasMessage("GitHub did not answer");
    }

    @Test
    void removesAKeyByIdOnce() {
        admin.removeDeployKey(API, TOKEN, REPO, "42");

        assertThat(github.calls("deleteDeployKey")).hasSize(1);
        assertThat(github.calls("deleteDeployKey").get(0).arguments()).containsExactly(42L);
    }

    @Test
    void aKeyAlreadyGoneIsDone() {
        github.failing.put("deleteDeployKey", failing(FailureKind.NOT_FOUND));

        admin.removeDeployKey(API, TOKEN, REPO, "42");

        assertThat(github.calls("deleteDeployKey")).hasSize(1);
        assertThat(github.calls("deployKeys")).isNotEmpty();
    }

    @Test
    void aMissingRepositoryIsNotAKeyAlreadyGone() {
        github.failing.put("deleteDeployKey", failing(FailureKind.NOT_FOUND));
        github.failing.put("deployKeys", failing(FailureKind.NOT_FOUND));

        assertThatThrownBy(() -> admin.removeDeployKey(API, TOKEN, REPO, "42"))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f -> assertThat(f.kind()).isEqualTo(AdminFailure.Kind.NO_SUCH_REPOSITORY));
    }

    @ParameterizedTest
    @EnumSource(FailureKind.class)
    void everyFailureOfAReadIsNamedByItsKind(FailureKind kind) throws Exception {
        github.failing.put(
                "deployKeys", kind == FailureKind.REFUSED ? refused(422) : failing(kind));

        final var expected =
                switch (kind) {
                    case WRITE_OUTCOME_UNKNOWN, UNAVAILABLE -> AdminFailure.Kind.UNREACHABLE;
                    case RATE_LIMITED -> AdminFailure.Kind.RATE_LIMITED;
                    case CREDENTIAL_REFUSED -> AdminFailure.Kind.CREDENTIAL_REFUSED;
                    case NOT_FOUND -> AdminFailure.Kind.NO_SUCH_REPOSITORY;
                    case MALFORMED, REFUSED, ATTACHMENT_NOT_SHOWN -> AdminFailure.Kind.FAILED;
                };
        assertThatThrownBy(() -> admin.deployKeys(API, TOKEN, REPO))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f -> {
                            assertThat(f.kind()).isEqualTo(expected);
                            assertThat(f.retryAfter())
                                    .isEqualTo(kind == FailureKind.RATE_LIMITED ? 7 : 0);
                        });
    }

    @Test
    void aWriteWithNoAnswerIsWriteOutcomeUnknownAndIsSentOnce() {
        github.failing.put("addDeployKey", failing(FailureKind.WRITE_OUTCOME_UNKNOWN));

        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, "host", KEY, true))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f ->
                                assertThat(f.kind())
                                        .isEqualTo(AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN));
        assertThat(github.calls("addDeployKey")).hasSize(1);
    }

    @Test
    void aWriteAnsweredUnreadablyIsWriteOutcomeUnknown() {
        github.failing.put("deleteDeployKey", failing(FailureKind.MALFORMED));

        assertThatThrownBy(() -> admin.removeDeployKey(API, TOKEN, REPO, "42"))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f ->
                                assertThat(f.kind())
                                        .isEqualTo(AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN));
    }

    private void exists(boolean isPrivate) {
        github.models.put(
                "acme/widgets",
                Models.of(
                        FullRepository.class,
                        "fullName",
                        "acme/widgets",
                        "_private",
                        isPrivate,
                        "htmlUrl",
                        URI.create("https://forge-says.example/x")));
    }

    private static void failsWith(Runnable call, String words) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f -> {
                            assertThat(f.kind()).isEqualTo(AdminFailure.Kind.FAILED);
                            assertThat(f.getMessage()).contains(words).doesNotContain(TOKEN);
                        });
    }

    @Test
    void makesAnEmptyPrivateRepositoryAndAnswersTheAddressBuiltFromTheWebRoot() {
        final RepositoryMaker.Made made =
                admin.createRepository(API, TOKEN, "acme", "widgets", true);

        assertThat(made)
                .isEqualTo(new RepositoryMaker.Made("https://github.com/acme/widgets", true));
        assertThat(github.creations).hasSize(1);
        assertThat(github.creations.get(0)._private()).isTrue();
        assertThat(github.creations.get(0).autoInit()).isFalse();
    }

    @Test
    void anEmptyRepositoryOfTheVisibilityAskedIsAnsweredAndNotCreated() {
        exists(true);

        assertThat(admin.createRepository(API, TOKEN, "acme", "widgets", true))
                .isEqualTo(new RepositoryMaker.Made("https://github.com/acme/widgets", false));
        assertThat(github.calls("createRepository")).isEmpty();
    }

    @Test
    void aRepositoryWhoseCommitsAnswer409IsEmpty() throws Exception {
        exists(true);
        github.failing.put("commits", refused(409));

        assertThat(admin.createRepository(API, TOKEN, "acme", "widgets", true).created()).isFalse();
    }

    @Test
    void aRepositoryOfOtherVisibilityIsNotTheOneAsked() {
        exists(false);
        failsWith(
                () -> admin.createRepository(API, TOKEN, "acme", "widgets", true),
                "other visibility");

        assertThat(github.calls("createRepository")).isEmpty();
    }

    @Test
    void aRepositoryHoldingACommitIsNotTheOneAsked() {
        exists(true);
        github.commitsOf.put(
                "acme/widgets",
                List.of(
                        Models.of(
                                org.fuin.porelo.forge.github.model.Commit.class,
                                "sha",
                                "a".repeat(40))));

        failsWith(
                () -> admin.createRepository(API, TOKEN, "acme", "widgets", true),
                "already stands");
        assertThat(github.calls("createRepository")).isEmpty();
    }

    @Test
    void aNameTakenAMomentAgoIsReadAgainAndAnswersOnlyWhenItIsTheOneAsked() throws Exception {
        for (final int status : new int[] {422, 409}) {
            github.failing.put("createRepository", refused(status));
            github.appearingOnCreate.put(
                    "acme/widgets",
                    Models.of(FullRepository.class, "fullName", "acme/widgets", "_private", true));

            assertThat(admin.createRepository(API, TOKEN, "acme", "widgets", true))
                    .isEqualTo(new RepositoryMaker.Made("https://github.com/acme/widgets", false));
            github.models.clear();
        }
        github.appearingOnCreate.put(
                "acme/widgets",
                Models.of(FullRepository.class, "fullName", "acme/widgets", "_private", false));
        failsWith(
                () -> admin.createRepository(API, TOKEN, "acme", "widgets", true),
                "other visibility");
    }

    @Test
    void aNameTakenThatTheTokenCannotReadIsFailed() throws Exception {
        github.failing.put("createRepository", refused(422));

        failsWith(
                () -> admin.createRepository(API, TOKEN, "acme", "widgets", true),
                "cannot read: HTTP 422 (forge words ***)");
        assertThatThrownBy(() -> admin.createRepository(API, TOKEN, "acme", "widgets", true))
                .as("what the log is written from")
                .hasCauseInstanceOf(GitHubException.class);
        assertThat(github.calls("createRepository")).hasSize(2);
        assertThat(github.calls("repository")).hasSize(4);
    }

    @Test
    void aMissingOrganizationIsNamedAndAWriteWithNoAnswerIsNeverRetried() {
        github.failing.put("createRepository", failing(FailureKind.NOT_FOUND));
        assertThatThrownBy(() -> admin.createRepository(API, TOKEN, "acme", "widgets", true))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f ->
                                assertThat(f.kind())
                                        .isEqualTo(AdminFailure.Kind.NO_SUCH_ORGANIZATION));

        github.failing.put("createRepository", failing(FailureKind.WRITE_OUTCOME_UNKNOWN));
        assertThatThrownBy(() -> admin.createRepository(API, TOKEN, "acme", "widgets", true))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f ->
                                assertThat(f.kind())
                                        .isEqualTo(AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN));
        assertThat(github.calls("createRepository")).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "acme/widgets",
                "https://other.example.test/acme/widgets",
                "http://github.com/acme/widgets",
                "https://github.com/acme",
                "https://github.com/acme/widgets/extra",
                "https://github.com/acme/widgets?x=1",
                "git@github.com:acme",
                "ssh://git@github.com/../widgets",
                "git@elsewhere.example:acme/widgets.git",
                "ssh://git@elsewhere.example:2222/acme/widgets",
                "file:///etc/passwd"
            })
    void anAddressThatIsNeitherHttpsNorSshOfThisInstanceIsRefusedBeforeAnyRequest(String address) {
        assertThatThrownBy(() -> admin.deployKeys(API, TOKEN, address))
                .isInstanceOf(InvalidArgument.class);
        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, address, "t", KEY, true))
                .isInstanceOf(InvalidArgument.class);
        assertThatThrownBy(() -> admin.removeDeployKey(API, TOKEN, address, "1"))
                .isInstanceOf(InvalidArgument.class);
        assertThat(github.calls).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\tb", "a\u0085b", "a\u2028b", "a\u0000b", "a\rb"})
    void aTitleWithAnyControlCharacterIsRefused(String title) {
        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, title, KEY, true))
                .isInstanceOf(InvalidArgument.class);
        assertThat(github.calls).isEmpty();
    }

    @Test
    void aTitleIsBoundedInCodePointsNotInChars() {
        final String fits = "\uD83D\uDE00".repeat(255);
        admin.addDeployKey(API, TOKEN, REPO, fits, KEY, true);

        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, fits + "x", KEY, true))
                .isInstanceOf(InvalidArgument.class);
    }

    @Test
    void otherArgumentsThatAreNoneAreRefusedBeforeAnyRequest() {
        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, " ", KEY, true))
                .isInstanceOf(InvalidArgument.class);
        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, "t", "not a key", true))
                .isInstanceOf(InvalidArgument.class)
                .hasMessageNotContaining("not a key");
        assertThatThrownBy(() -> admin.removeDeployKey(API, TOKEN, REPO, "0x1"))
                .isInstanceOf(InvalidArgument.class);
        assertThatThrownBy(() -> admin.createRepository(API, TOKEN, "a/b", "w", true))
                .isInstanceOf(InvalidArgument.class);
        assertThatThrownBy(() -> admin.createRepository(API, TOKEN, "acme", "w.git", true))
                .isInstanceOf(InvalidArgument.class);
        assertThatThrownBy(() -> admin.deployKeys("https://api.github.com/", TOKEN, REPO))
                .isInstanceOf(InvalidArgument.class);
        assertThat(github.calls).isEmpty();
    }
}
