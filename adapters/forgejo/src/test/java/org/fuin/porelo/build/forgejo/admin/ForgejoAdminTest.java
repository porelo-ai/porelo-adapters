package org.fuin.porelo.build.forgejo.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.build.forgejo.FakeForgejo;
import org.fuin.porelo.build.forgejo.FakeForgejo.Failure;
import org.fuin.porelo.build.http.admin.AdminFailure;
import org.fuin.porelo.build.http.admin.DeployKeys;
import org.fuin.porelo.build.http.admin.InvalidArgument;
import org.fuin.porelo.build.http.admin.RepositoryMaker;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.Page;
import org.fuin.porelo.forge.forgejo.model.DeployKey;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ForgejoAdminTest {

    private static final String API = "https://forge.example.test/";
    private static final String TOKEN = "fixture-token-8c1f";
    private static final String REPO = "https://forge.example.test/acme/widgets";
    private static final String KEY =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFixtureFixtureFixture1234 host";

    private static final String BLOB = "AAAAC3NzaC1lZDI1NTE5AAAAIFixtureFixtureFixture1234";

    private FakeForgejo forgejo;
    private ForgejoAdmin admin;

    @BeforeEach
    void setUp() {
        forgejo = new FakeForgejo(API).token(TOKEN).answer("commits:acme/widgets", List.of());
        admin = new ForgejoAdmin(root -> forgejo, Duration.ofSeconds(30), Clock.systemUTC());
    }

    private static DeployKey held(long id, String title, String key, boolean readOnly) {
        return FakeForgejo.make(
                DeployKey.class, "id", id, "title", title, "key", key, "readOnly", readOnly);
    }

    private static Repository repository(String fullName) {
        return FakeForgejo.make(
                Repository.class,
                "fullName",
                fullName,
                "htmlUrl",
                "https://forge.example.test/" + fullName);
    }

    private static ForgejoException refused(int status) {
        return ForgejoException.refused(status, "forge words ***");
    }

    private static List<String> asked(FakeForgejo fake, String what) {
        return fake.calls().stream()
                .filter(call -> call.what().equals(what))
                .map(call -> call.owner() + "/" + call.repo() + " " + call.detail())
                .toList();
    }

    @Test
    void listsEveryPageUntilAnEmptyOneEvenWhenTheForgeSaysNoMoreFollows() {
        forgejo.deployKeyPages(
                page ->
                        switch (page) {
                            case 1 -> new Page<>(List.of(held(5, "a", KEY, true)), false);
                            case 2 ->
                                    new Page<>(
                                            List.of(held(6, "b", "ssh-rsa AAAAB3NzaC1yc2E", false)),
                                            false);
                            default -> new Page<DeployKey>(List.of(), false);
                        });

        final var keys =
                admin.deployKeys(API, TOKEN, "ssh://git@forge.example.test/acme/widgets.git");

        assertThat(keys)
                .extracting(k -> k.id() + ":" + k.title() + ":" + k.readOnly())
                .containsExactly("5:a:true", "6:b:false");
        assertThat(asked(forgejo, "deployKeys"))
                .as("pages of at most 50, Forgejo's default maximum")
                .containsExactly("acme/widgets 1 50", "acme/widgets 2 50", "acme/widgets 3 50");
        assertThat(forgejo.calls()).allSatisfy(c -> assertThat(c.deadline()).isNotNull());
    }

    @Test
    void theKeysOfARepositoryOnTheLoopbackAreListedOverHttp() {
        forgejo.deployKeyPages(page -> new Page<DeployKey>(List.of(), false));

        final String web = "http://127.0.0.1:3000/";
        assertThat(admin.deployKeys(web, TOKEN, web + "acme/widgets.git")).isEmpty();
        assertThat(asked(forgejo, "deployKeys")).containsExactly("acme/widgets 1 50");
    }

    @Test
    void aListThatRepeatsAKeyIsFailed() {
        forgejo.deployKeyPages(page -> new Page<>(List.of(held(5, "a", KEY, true)), true));

        assertThatThrownBy(() -> admin.deployKeys(API, TOKEN, REPO))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f -> assertThat(f.kind()).isEqualTo(AdminFailure.Kind.FAILED));
    }

    @Test
    void aListThatDoesNotEndIsFailedAtTheBound() {
        forgejo.deployKeyPages(
                page -> new Page<>(List.of(held(page, "a", "k" + page, true)), true));

        assertThatThrownBy(() -> admin.deployKeys(API, TOKEN, REPO))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f -> assertThat(f.kind()).isEqualTo(AdminFailure.Kind.FAILED));
        assertThat(asked(forgejo, "deployKeys"))
                .as("2,000 keys at 50 a page are read before the list is given up")
                .hasSize(40);
    }

    @Test
    void addsAKeyOnceAndAnswersItsId() {
        forgejo.addedKey(held(77, "host", KEY, true));

        assertThat(admin.addDeployKey(API, TOKEN, REPO, "host", KEY, true))
                .isEqualTo(new DeployKeys.Added("77", true));
        assertThat(asked(forgejo, "addDeployKey")).containsExactly("acme/widgets host true");
    }

    @Test
    void aKeyAlreadyThereUnderAnotherTitleIsAnsweredNotAddedAgain() {
        forgejo.deployKeyPages(
                page ->
                        new Page<>(
                                page > 1
                                        ? List.<DeployKey>of()
                                        : List.of(
                                                held(
                                                        9,
                                                        "someone's",
                                                        KEY.replace(" host", " other"),
                                                        true)),
                                false));

        assertThat(admin.addDeployKey(API, TOKEN, REPO, "host", KEY, true))
                .isEqualTo(new DeployKeys.Added("9", false));
        assertThat(asked(forgejo, "addDeployKey")).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theRequestCarriesTheReadOnlyFlagExactlyAsAsked(boolean readOnly) {
        forgejo.addedKey(held(77, "host", KEY, readOnly));

        admin.addDeployKey(API, TOKEN, REPO, "host", KEY, readOnly);

        assertThat(asked(forgejo, "addDeployKey")).containsExactly("acme/widgets host " + readOnly);
    }

    @Test
    void aRefusedAddNamesOnlyItsStatusAndNeverTheKey() throws Exception {
        forgejo.addedKey(refused(422));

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
        forgejo.addedKey(ForgejoException.refused(422, KEY + " is in use; " + BLOB));

        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, "host", KEY, true))
                .isInstanceOf(AdminFailure.class)
                .hasMessageContaining("HTTP 422 (*** is in use; ***)")
                .hasMessageNotContaining(BLOB);
    }

    @Test
    void aNameTakenByARefusalAboutSomethingElseIsAnsweredWithForgejosWords() {
        // Harm: a quota that reads like a repository of that name.
        forgejo.repository(new FakeForgejo.Failure(FailureKind.NOT_FOUND))
                .createdRepository(ForgejoException.refused(422, "quota exceeded"), null);

        assertThatThrownBy(() -> admin.createRepository(API, TOKEN, "acme", "widgets", true))
                .isInstanceOf(AdminFailure.class)
                .hasMessageContaining("HTTP 422 (quota exceeded)")
                .as("what the log is written from")
                .hasCauseInstanceOf(ForgejoException.class);
    }

    @Test
    void removesAKeyByIdAndOneAlreadyGoneIsDone() {
        admin.removeDeployKey(API, TOKEN, REPO, "42");
        assertThat(asked(forgejo, "deleteDeployKey")).containsExactly("acme/widgets 42");

        forgejo.deletedKey(new Failure(FailureKind.NOT_FOUND));
        admin.removeDeployKey(API, TOKEN, REPO, "42");
        assertThat(asked(forgejo, "deleteDeployKey")).hasSize(2);
    }

    @Test
    void aMissingRepositoryIsNotAKeyAlreadyGone() {
        forgejo.deletedKey(new Failure(FailureKind.NOT_FOUND));
        forgejo.deployKeyPages(page -> new Failure(FailureKind.NOT_FOUND));

        assertThatThrownBy(() -> admin.removeDeployKey(API, TOKEN, REPO, "42"))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f -> assertThat(f.kind()).isEqualTo(AdminFailure.Kind.NO_SUCH_REPOSITORY));
    }

    @ParameterizedTest
    @EnumSource(FailureKind.class)
    void everyFailureOfAReadIsNamedByKindAndCarriesNoWordOfTheForge(FailureKind kind)
            throws Exception {
        forgejo.deployKeyPages(
                page ->
                        kind == FailureKind.REFUSED
                                ? refused(422)
                                : new Failure(kind, Duration.ofSeconds(7)));

        final var expected =
                switch (kind) {
                    case WRITE_OUTCOME_UNKNOWN, UNAVAILABLE -> AdminFailure.Kind.UNREACHABLE;
                    case RATE_LIMITED -> AdminFailure.Kind.RATE_LIMITED;
                    case CREDENTIAL_REFUSED -> AdminFailure.Kind.CREDENTIAL_REFUSED;
                    case NOT_FOUND -> AdminFailure.Kind.NO_SUCH_REPOSITORY;
                    case MALFORMED, REFUSED -> AdminFailure.Kind.FAILED;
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
        forgejo.addedKey(new Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));

        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, "host", KEY, true))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f ->
                                assertThat(f.kind())
                                        .isEqualTo(AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN));
        assertThat(asked(forgejo, "addDeployKey")).hasSize(1);
    }

    @Test
    void aWriteAnsweredUnreadablyIsWriteOutcomeUnknown() {
        forgejo.deletedKey(new Failure(FailureKind.MALFORMED));

        assertThatThrownBy(() -> admin.removeDeployKey(API, TOKEN, REPO, "42"))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f ->
                                assertThat(f.kind())
                                        .isEqualTo(AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN));
    }

    private static Repository exists(Boolean isPrivate) {
        return FakeForgejo.make(
                Repository.class,
                "fullName",
                "acme/widgets",
                "_private",
                isPrivate,
                "htmlUrl",
                "https://forge-says.example/x");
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
        forgejo.repository(new Failure(FailureKind.NOT_FOUND));
        forgejo.createdRepository(exists(true), null);

        assertThat(admin.createRepository(API, TOKEN, "acme", "widgets", true))
                .isEqualTo(
                        new RepositoryMaker.Made("https://forge.example.test/acme/widgets", true));
        assertThat(asked(forgejo, "createRepository"))
                .containsExactly("acme/ widgets private=true autoInit=false defaultBranch=main");
    }

    @Test
    void anEmptyRepositoryOfTheVisibilityAskedIsAnsweredAndNotCreated() {
        forgejo.repository(exists(true));

        assertThat(admin.createRepository(API, TOKEN, "acme", "widgets", true))
                .isEqualTo(
                        new RepositoryMaker.Made("https://forge.example.test/acme/widgets", false));
        assertThat(asked(forgejo, "createRepository")).isEmpty();
    }

    @Test
    void aRepositoryWhoseCommitsAnswer409IsEmpty() throws Exception {
        forgejo.repository(exists(true));
        forgejo.answer("commits:acme/widgets", refused(409));

        assertThat(admin.createRepository(API, TOKEN, "acme", "widgets", true).created()).isFalse();
    }

    @Test
    void aRepositoryOfOtherOrUnknownVisibilityIsNotTheOneAsked() {
        forgejo.repository(exists(false));
        failsWith(
                () -> admin.createRepository(API, TOKEN, "acme", "widgets", true),
                "other visibility");

        forgejo.repository(exists(null));
        failsWith(
                () -> admin.createRepository(API, TOKEN, "acme", "widgets", true),
                "other visibility");
        assertThat(asked(forgejo, "createRepository")).isEmpty();
    }

    @Test
    void aRepositoryHoldingACommitIsNotTheOneAsked() {
        forgejo.repository(exists(true));
        forgejo.answer(
                "commits:acme/widgets",
                List.of(FakeForgejo.make(org.fuin.porelo.forge.forgejo.model.Commit.class)));

        failsWith(
                () -> admin.createRepository(API, TOKEN, "acme", "widgets", true),
                "already stands");
        assertThat(asked(forgejo, "createRepository")).isEmpty();
    }

    @Test
    void aNameTakenAMomentAgoIsReadAgainAndAnswersOnlyWhenItIsTheOneAsked() throws Exception {
        for (final int status : new int[] {409, 422}) {
            forgejo.repository(new Failure(FailureKind.NOT_FOUND));
            forgejo.createdRepository(refused(status), exists(true));
            assertThat(admin.createRepository(API, TOKEN, "acme", "widgets", true))
                    .isEqualTo(
                            new RepositoryMaker.Made(
                                    "https://forge.example.test/acme/widgets", false));
        }
        forgejo.repository(new Failure(FailureKind.NOT_FOUND));
        forgejo.createdRepository(refused(409), exists(false));
        failsWith(
                () -> admin.createRepository(API, TOKEN, "acme", "widgets", true),
                "other visibility");
    }

    @Test
    void aNameTakenThatTheTokenCannotReadIsFailed() throws Exception {
        forgejo.repository(new Failure(FailureKind.NOT_FOUND));
        forgejo.createdRepository(refused(409), null);

        failsWith(() -> admin.createRepository(API, TOKEN, "acme", "widgets", true), "cannot read");
        assertThat(asked(forgejo, "createRepository")).hasSize(1);
    }

    @Test
    void aMissingOrganizationIsNamedAndAWriteWithNoAnswerIsNeverRetried() {
        forgejo.repository(new Failure(FailureKind.NOT_FOUND));
        forgejo.createdRepository(new Failure(FailureKind.NOT_FOUND), null);
        assertThatThrownBy(() -> admin.createRepository(API, TOKEN, "acme", "widgets", true))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f ->
                                assertThat(f.kind())
                                        .isEqualTo(AdminFailure.Kind.NO_SUCH_ORGANIZATION));

        forgejo.createdRepository(new Failure(FailureKind.WRITE_OUTCOME_UNKNOWN), null);
        assertThatThrownBy(() -> admin.createRepository(API, TOKEN, "acme", "widgets", true))
                .isInstanceOfSatisfying(
                        AdminFailure.class,
                        f ->
                                assertThat(f.kind())
                                        .isEqualTo(AdminFailure.Kind.WRITE_OUTCOME_UNKNOWN));
        assertThat(asked(forgejo, "createRepository")).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "acme/widgets",
                "https://other.example.test/acme/widgets",
                "http://forge.example.test/acme/widgets",
                "https://forge.example.test/acme",
                "https://forge.example.test/acme/widgets/extra",
                "git@forge.example.test:acme",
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
        assertThat(forgejo.calls()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\tb", "a\u0085b", "a\u2028b", "a\u0000b", "a\rb"})
    void aTitleWithAnyControlCharacterIsRefused(String title) {
        assertThatThrownBy(() -> admin.addDeployKey(API, TOKEN, REPO, title, KEY, true))
                .isInstanceOf(InvalidArgument.class);
        assertThat(forgejo.calls()).isEmpty();
    }

    @Test
    void aTitleIsBoundedInCodePointsNotInChars() {
        forgejo.addedKey(held(1, "t", KEY, true));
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
        assertThatThrownBy(
                        () -> admin.deployKeys("https://forge.example.test/api/v1/", TOKEN, REPO))
                .isInstanceOf(InvalidArgument.class);
        assertThat(forgejo.calls()).isEmpty();
    }
}
