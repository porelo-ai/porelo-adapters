package org.fuin.porelo.build.forgejo.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.api.DirectoryReader.KeyKind;
import org.fuin.porelo.build.api.DirectoryReader.Role;
import org.fuin.porelo.build.api.ReachableRepository;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.build.api.TokenReach.Need;
import org.fuin.porelo.build.api.TokenReach.State;
import org.fuin.porelo.build.forgejo.FakeForgejo;
import org.fuin.porelo.build.forgejo.FakeForgejo.Failure;
import org.fuin.porelo.build.forgejo.review.ForgejoSignIn;
import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.Commit;
import org.fuin.porelo.forge.forgejo.model.Organization;
import org.fuin.porelo.forge.forgejo.model.OrganizationPermissions;
import org.fuin.porelo.forge.forgejo.model.Permission;
import org.fuin.porelo.forge.forgejo.model.PublicKey;
import org.fuin.porelo.forge.forgejo.model.Repository;
import org.fuin.porelo.forge.forgejo.model.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class ForgejoDirectoryTest {

    private static final String WEB = "https://git.example/";

    private static final String TOKEN = "fj_secret-token-value";

    private static final String SHA = "c".repeat(40);

    private final FakeForgejo forge = new FakeForgejo(WEB).token(TOKEN);

    private final ForgejoDirectory directory =
            new ForgejoDirectory(
                    web -> forge,
                    Duration.ofSeconds(30),
                    Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

    private static DirectoryFailure failureOf(Runnable call) {
        try {
            call.run();
        } catch (DirectoryFailure failure) {
            return failure;
        }
        throw new AssertionError("no failure");
    }

    private static OrganizationPermissions permissions(
            boolean owner, boolean admin, boolean read, boolean write) {
        return FakeForgejo.make(
                OrganizationPermissions.class,
                "isOwner",
                owner,
                "isAdmin",
                admin,
                "canRead",
                read,
                "canWrite",
                write);
    }

    private static PublicKey key(String line) {
        return FakeForgejo.make(PublicKey.class, "key", line);
    }

    // --- profile ---

    @Test
    void aProfileIsShownToATokenWithoutBlankFields() {
        forge.answer(
                "profile:ann",
                FakeForgejo.make(User.class, "login", "ann", "fullName", "Ann A", "email", ""));

        final var profile = directory.profile(WEB, TOKEN, "ann");

        assertThat(profile.login()).isEqualTo("ann");
        assertThat(profile.name()).isEqualTo("Ann A");
        assertThat(profile.email()).isNull();
    }

    @Test
    void aProfileWithNoTokenIsRefusedBeforeAnyRequest() {
        assertThat(failureOf(() -> directory.profile(WEB, null, "ann")).kind())
                .isEqualTo(Kind.CREDENTIAL_REFUSED);
        assertThat(forge.calls()).isEmpty();
    }

    @Test
    void aProfileOfAnUnknownLoginIsNoSuchAccount() {
        forge.answer("profile:ghost", new Failure(FailureKind.NOT_FOUND));

        assertThat(failureOf(() -> directory.profile(WEB, TOKEN, "ghost")).kind())
                .isEqualTo(Kind.NO_SUCH_ACCOUNT);
    }

    @Test
    void anAddressThatIsNoInstanceIsRefusedBeforeAnyRequest() {
        assertThat(failureOf(() -> directory.profile("http://git.example/", TOKEN, "ann")).kind())
                .isEqualTo(Kind.FAILED);
        assertThat(forge.calls()).isEmpty();
    }

    // --- keys ---

    @Test
    void signingKeysAreNotListedAndNothingIsAsked() {
        final DirectoryFailure failure =
                failureOf(() -> directory.keys(WEB, TOKEN, "ann", KeyKind.SIGNING));

        assertThat(failure.kind()).isEqualTo(Kind.NOT_SUPPORTED);
        assertThat(failure.function()).isEqualTo("keys:signing");
        assertThat(forge.calls()).isEmpty();
    }

    @Test
    void keysAreEd25519OnlyWithoutCommentsAndAcrossPages() {
        final List<PublicKey> listed = new ArrayList<>();
        listed.add(key("ssh-rsa AAAAB3 old"));
        for (int index = 0; index < 120; index++) {
            listed.add(key("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAI" + index + " comment"));
        }
        listed.add(key("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAI0 again"));
        forge.answer("keys:ann", listed);

        final List<String> keys = directory.keys(WEB, TOKEN, "ann", KeyKind.AUTHENTICATION);

        assertThat(keys).hasSize(120).first().isEqualTo("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAI0");
        assertThat(keys).allMatch(line -> line.startsWith("ssh-ed25519 "));
        assertThat(forge.asked())
                .as("pages of at most 50, Forgejo's default maximum, until the list ends")
                .containsExactly(
                        "userKeys ann page 1 of 50",
                        "userKeys ann page 2 of 50",
                        "userKeys ann page 3 of 50");
    }

    @Test
    void keysOfAnUnknownLoginAreNoSuchAccount() {
        forge.answer("keys:ghost", new Failure(FailureKind.NOT_FOUND));

        assertThat(
                        failureOf(() -> directory.keys(WEB, TOKEN, "ghost", KeyKind.AUTHENTICATION))
                                .kind())
                .isEqualTo(Kind.NO_SUCH_ACCOUNT);
    }

    @Test
    void keysWithNoTokenComeFromTheTokenlessKeyPage() {
        forge.answer(
                "plain:ann",
                List.of(
                        "ssh-rsa AAAAB3 old",
                        "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIx comment",
                        "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIx comment"));

        assertThat(directory.keys(WEB, null, "ann", KeyKind.AUTHENTICATION))
                .containsExactly("ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIx");
        assertThat(forge.asked()).containsExactly("plainKeys ann");
        assertThat(forge.calls().getFirst().token()).isEmpty();
    }

    @Test
    void aMissingLoginOnTheKeyPageIsNoSuchAccount() {
        forge.answer("plain:ghost", new Failure(FailureKind.NOT_FOUND));

        assertThat(
                        failureOf(() -> directory.keys(WEB, null, "ghost", KeyKind.AUTHENTICATION))
                                .kind())
                .isEqualTo(Kind.NO_SUCH_ACCOUNT);
    }

    @Test
    void theTokenGoesToTheProfileAndKeyCalls() {
        forge.answer("profile:ann", FakeForgejo.make(User.class, "login", "ann"));
        forge.answer("keys:ann", List.of());

        directory.profile(WEB, TOKEN, "ann");
        directory.keys(WEB, TOKEN, "ann", KeyKind.AUTHENTICATION);

        assertThat(forge.calls()).extracting("token").containsOnly(TOKEN);
    }

    // --- membership ---

    @Test
    void anOwnerIsOwnerAReaderMemberAndAStrangerNone() {
        forge.answer("permissions", permissions(true, true, true, true));
        assertThat(directory.membership(WEB, TOKEN, "acme", "ann")).isEqualTo(Role.OWNER);

        forge.answer("permissions", permissions(false, false, true, false));
        assertThat(directory.membership(WEB, TOKEN, "acme", "bob")).isEqualTo(Role.MEMBER);

        forge.answer("permissions", permissions(false, false, false, false));
        assertThat(directory.membership(WEB, TOKEN, "acme", "cy")).isEqualTo(Role.NONE);
        assertThat(forge.asked())
                .containsExactly(
                        "organizationPermissions ann acme",
                        "organizationPermissions bob acme",
                        "organizationPermissions cy acme");
    }

    @Test
    void withNoLoginTheTokensOwnAccountIsAsked() {
        forge.user(FakeForgejo.user(7, "me"));
        forge.answer("permissions", permissions(true, true, true, true));

        assertThat(directory.membership(WEB, TOKEN, "acme", null)).isEqualTo(Role.OWNER);
        assertThat(forge.asked()).containsExactly("user", "organizationPermissions me acme");
    }

    @Test
    void anOrganizationForgejoAnswers404ForIsNoSuchOrganization() {
        forge.answer("permissions", new Failure(FailureKind.NOT_FOUND));

        assertThat(failureOf(() -> directory.membership(WEB, TOKEN, "acme", "ann")).kind())
                .isEqualTo(Kind.NO_SUCH_ORGANIZATION);
    }

    @Test
    void aTokenLackingTheScopeIsNoAnswerAboutThePerson() {
        forge.answer(
                "permissions",
                ForgejoException.refused(
                        403,
                        "token does not have at least one of required scope(s): ["
                                + "read:organization"
                                + "]"));

        final DirectoryFailure failure =
                failureOf(() -> directory.membership(WEB, TOKEN, "acme", "ann"));
        assertThat(failure.kind()).isEqualTo(Kind.FAILED);
        assertThat(failure)
                .as("Forgejo's words name the scope")
                .hasMessageContaining("HTTP 403 (token does not have at least one of required");
    }

    @Test
    void aRefusedTokenIsCredentialRefused() {
        forge.answer("permissions", new Failure(FailureKind.CREDENTIAL_REFUSED));

        assertThat(failureOf(() -> directory.membership(WEB, TOKEN, "acme", "ann")).kind())
                .isEqualTo(Kind.CREDENTIAL_REFUSED);
    }

    // --- reach ---

    private void reachable() {
        forge.user(FakeForgejo.user(7, "me"));
        forge.answer("permissions", permissions(true, true, true, true));
        forge.answer("organization", FakeForgejo.make(Organization.class));
        forge.repository(FakeForgejo.repository("acme/app", "main"));
    }

    private static List<State> states(List<TokenReach> reach) {
        return reach.stream().map(TokenReach::state).toList();
    }

    /**
     * Harm: a person signs in, and what the token serves is refused for a scope nobody asked for,
     * so an organization is joined unread.
     */
    @Test
    void theSignInAsksForWhatAPersonsTokenServes() {
        reachable();
        final String asked = ForgejoSignIn.grant(forge, "client").scopes();

        assertThat(asked.split(" "))
                .as("the scopes the reach names, but for making a repository in an organization")
                .containsAll(
                        directory.reach(WEB, TOKEN, "acme", "app").stream()
                                .filter(each -> each.need() != Need.ADMINISTRATION)
                                .map(TokenReach::permission)
                                .toList())
                .as("the scope the account is read with")
                .contains("read:user")
                .as("the scope a pull request's closing comment is written with")
                .contains("write:issue")
                .as("nothing beside them")
                .hasSize(4);
    }

    @Test
    void aTokenThatReadsEverythingIsReadyForMembersAndUnknownForWrites() {
        reachable();

        final var reach = directory.reach(WEB, TOKEN, "acme", "app");

        assertThat(states(reach))
                .containsExactly(State.READY, State.UNKNOWN, State.UNKNOWN, State.UNKNOWN);
        assertThat(reach)
                .extracting(TokenReach::permission)
                .containsExactly(
                        "read:organization",
                        "write:organization",
                        "write:repository",
                        "write:repository");
        assertThat(forge.asked())
                .containsExactly(
                        "user",
                        "organizationPermissions me acme",
                        "organization acme",
                        "repository");
    }

    @Test
    void aRefusedTokenOnTheAccountReadIsCredentialRefusedNotFourUnknowns() {
        reachable();
        forge.user(new Failure(FailureKind.CREDENTIAL_REFUSED));

        assertThat(failureOf(() -> directory.reach(WEB, TOKEN, "acme", "app")).kind())
                .isEqualTo(Kind.CREDENTIAL_REFUSED);
    }

    @Test
    void aRateLimitOnTheAccountReadSaysNothingOfTheReach() {
        reachable();
        forge.user(new Failure(FailureKind.RATE_LIMITED, Duration.ofSeconds(3)));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app"))).containsOnly(State.UNKNOWN);
    }

    @Test
    void aRefusalNamingAScopeIsMissingAndNamesIt() {
        reachable();
        forge.answer(
                "permissions",
                ForgejoException.refused(
                        403,
                        "token does not have at least one of required scope(s): ["
                                + "read:org, read:user"
                                + "]"));
        forge.answer(
                "organization",
                ForgejoException.refused(
                        403,
                        "token does not have at least one of required scope(s): ["
                                + "write:organization"
                                + "]"));

        final var reach = directory.reach(WEB, TOKEN, "acme", "app");

        assertThat(states(reach))
                .containsExactly(State.MISSING, State.MISSING, State.UNKNOWN, State.UNKNOWN);
        assertThat(reach.getFirst().permission()).isEqualTo("read:org, read:user");
    }

    @Test
    void aRefusedTokenIsNotAMissingScope() {
        reachable();
        forge.answer("organization", new Failure(FailureKind.CREDENTIAL_REFUSED));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app")).get(1))
                .isEqualTo(State.UNKNOWN);
    }

    @Test
    void aRateLimitOrAnotherRefusalIsUnknownNeverMissing() {
        reachable();
        forge.answer("permissions", new Failure(FailureKind.RATE_LIMITED, Duration.ofSeconds(3)));
        forge.answer("organization", ForgejoException.refused(403, "forbidden"));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app"))).containsOnly(State.UNKNOWN);
    }

    @Test
    void anAccountForgejoDoesNotAnswerLeavesEveryNeedUnknown() {
        forge.user(new Failure(FailureKind.UNAVAILABLE));

        final var reach = directory.reach(WEB, TOKEN, "acme", "app");

        assertThat(reach).hasSize(4);
        assertThat(states(reach)).containsOnly(State.UNKNOWN);
        assertThat(forge.asked()).containsExactly("user");
    }

    // --- repositories ---

    @Test
    void repositoriesComeInPagesWithTheirOriginalAddress() {
        final List<Repository> all = new ArrayList<>();
        all.add(
                FakeForgejo.make(
                        Repository.class,
                        "name",
                        "mirror",
                        "mirror",
                        true,
                        "originalUrl",
                        "https://o.example/m"));
        for (int index = 0; index < 50; index++) {
            all.add(FakeForgejo.make(Repository.class, "name", "plain" + index, "originalUrl", ""));
        }
        forge.answer("repositories", all);

        final var first = directory.repositories(WEB, TOKEN, "acme", null);

        assertThat(first.repositories()).hasSize(50);
        assertThat(first.repositories().getFirst().originalUrl()).isEqualTo("https://o.example/m");
        assertThat(first.repositories().get(1).originalUrl()).isNull();
        assertThat(first.cursor()).isEqualTo("2");

        final var last = directory.repositories(WEB, TOKEN, "acme", first.cursor());

        assertThat(last.repositories()).extracting("name").containsExactly("plain49");
        assertThat(last.cursor()).isNull();
    }

    @Test
    void onlyAMirrorShowsItsOriginalAddressAndNeverItsCredentials() {
        forge.answer(
                "repositories",
                List.of(
                        FakeForgejo.make(
                                Repository.class,
                                "name",
                                "migrated",
                                "mirror",
                                false,
                                "originalUrl",
                                "https://o.example/m"),
                        FakeForgejo.make(
                                Repository.class,
                                "name",
                                "secret",
                                "mirror",
                                true,
                                "originalUrl",
                                "https://user:pw@o.example:8443/a/b.git?x=1#f"),
                        FakeForgejo.make(
                                Repository.class,
                                "name",
                                "relative",
                                "mirror",
                                true,
                                "originalUrl",
                                "../elsewhere"),
                        FakeForgejo.make(
                                Repository.class,
                                "name",
                                "ssh",
                                "mirror",
                                true,
                                "originalUrl",
                                "ssh://git@o.example/a/b"),
                        FakeForgejo.make(Repository.class, "name", "none", "mirror", true)));

        final var page = directory.repositories(WEB, TOKEN, "acme", null);

        assertThat(page.repositories())
                .extracting("name", "originalUrl")
                .containsExactly(
                        org.assertj.core.api.Assertions.tuple("migrated", null),
                        org.assertj.core.api.Assertions.tuple(
                                "secret", "https://o.example:8443/a/b.git?x=1"),
                        org.assertj.core.api.Assertions.tuple("relative", null),
                        org.assertj.core.api.Assertions.tuple("ssh", null),
                        org.assertj.core.api.Assertions.tuple("none", null));
    }

    @Test
    void noCursorIsGivenThatTheAdapterWouldLaterRefuse() {
        forge.answer(
                "repositories",
                new org.fuin.porelo.forge.forgejo.Page<Repository>(List.of(), true));

        assertThat(directory.repositories(WEB, TOKEN, "acme", "999998").cursor())
                .isEqualTo("999999");
        final var last = directory.repositories(WEB, TOKEN, "acme", "999999");

        assertThat(last.cursor()).isNull();
        assertThat(directory.repositories(WEB, TOKEN, "acme", last.cursor())).isNotNull();
    }

    @Test
    void aCursorThisAdapterDidNotGiveIsRefusedBeforeAnyRequest() {
        assertThat(failureOf(() -> directory.repositories(WEB, TOKEN, "acme", "../x")).kind())
                .isEqualTo(Kind.FAILED);
        assertThat(failureOf(() -> directory.repositories(WEB, TOKEN, "acme", "0")).kind())
                .isEqualTo(Kind.FAILED);
        assertThat(forge.calls()).isEmpty();
    }

    @Test
    void anOrganizationForgejoDoesNotKnowIsNoSuchOrganization() {
        forge.answer("repositories", new Failure(FailureKind.NOT_FOUND));

        assertThat(failureOf(() -> directory.repositories(WEB, TOKEN, "acme", null)).kind())
                .isEqualTo(Kind.NO_SUCH_ORGANIZATION);
    }

    // --- reachable ---

    private static Repository reached(String fullName, Object... more) {
        final List<Object> named =
                new ArrayList<>(
                        List.of(
                                "fullName",
                                fullName,
                                "cloneUrl",
                                WEB + fullName + ".git",
                                "_private",
                                false));
        named.addAll(List.of(more));
        return FakeForgejo.make(Repository.class, named.toArray());
    }

    @Test
    void whatTheTokenReachesIsAnsweredWithWhatTheForgeSaysAndNothingGuessed() {
        forge.answer(
                "reachable",
                List.of(
                        reached(
                                "acme/app",
                                "sshUrl",
                                "git@forge:acme/app.git",
                                "defaultBranch",
                                "main",
                                "_private",
                                true,
                                "permissions",
                                FakeForgejo.make(Permission.class, "push", false)),
                        reached("ann/bare", "sshUrl", "", "defaultBranch", "main", "empty", true)));

        final var page = directory.reachable(WEB, TOKEN, null, null);

        assertThat(page.repositories())
                .containsExactly(
                        new ReachableRepository(
                                "acme/app",
                                WEB + "acme/app.git",
                                "git@forge:acme/app.git",
                                "main",
                                true,
                                false),
                        new ReachableRepository(
                                "ann/bare", WEB + "ann/bare.git", null, null, false, null));
        assertThat(page.cursor()).isNull();
    }

    @Test
    void theReachableRepositoriesGoOnAtTheCursorUntilNoneIsLeft() {
        final List<Repository> all = new ArrayList<>();
        for (int index = 0; index < 51; index++) {
            all.add(reached("acme/r" + index));
        }
        forge.answer("reachable", all);

        final var first = directory.reachable(WEB, TOKEN, null, null);
        final var last = directory.reachable(WEB, TOKEN, null, first.cursor());

        assertThat(first.repositories()).hasSize(50);
        assertThat(first.cursor()).isEqualTo("2");
        assertThat(last.repositories()).extracting("fullName").containsExactly("acme/r50");
        assertThat(last.cursor()).isNull();
    }

    @Test
    void anInstanceThatCapsItsPagesAtFiftyIsReadWhole() {
        final List<Repository> all = new ArrayList<>();
        for (int index = 0; index < 127; index++) {
            all.add(reached("acme/r" + index));
        }
        forge.answer("reachable", all);

        final List<String> names = new ArrayList<>();
        String cursor = null;
        do {
            final var page = directory.reachable(WEB, TOKEN, null, cursor);
            page.repositories().forEach(each -> names.add(each.fullName()));
            cursor = page.cursor();
        } while (cursor != null);

        assertThat(names)
                .as("every repository, none cut off by the instance's cap")
                .containsExactlyElementsOf(all.stream().map(Repository::fullName).toList());
        assertThat(forge.calls()).as("the requests of 50, 50 and 27").hasSize(3);
    }

    @Test
    void aSearchKeepsMatchingNamesAndAnEmptyPageStillNamesTheNext() {
        final List<Repository> all = new ArrayList<>();
        for (int index = 0; index < 51; index++) {
            all.add(reached("acme/r" + index));
        }
        forge.answer("reachable", all);

        final var first = directory.reachable(WEB, TOKEN, "ACME/R50", null);
        final var last = directory.reachable(WEB, TOKEN, "ACME/R50", first.cursor());

        assertThat(first.repositories()).isEmpty();
        assertThat(first.cursor()).as("the caller must not stop here").isEqualTo("2");
        assertThat(last.repositories()).extracting("fullName").containsExactly("acme/r50");
    }

    @Test
    void aReachableCursorThisAdapterDidNotGiveIsRefusedBeforeAnyRequest() {
        for (final String cursor : List.of("", "0", "-1", "../x", "1000000")) {
            assertThat(failureOf(() -> directory.reachable(WEB, TOKEN, null, cursor)).kind())
                    .as(cursor)
                    .isEqualTo(Kind.FAILED);
        }
        assertThat(forge.calls()).isEmpty();
    }

    @Test
    void aRefusedTokenReachesNothingAndIsNotNamed() {
        forge.answer("reachable", new Failure(FailureKind.CREDENTIAL_REFUSED));

        assertThatThrownBy(() -> directory.reachable(WEB, TOKEN, null, null))
                .isInstanceOfSatisfying(
                        DirectoryFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(Kind.CREDENTIAL_REFUSED))
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void aReachableRepositoryWithoutANameFailsThePage() {
        forge.answer("reachable", List.of(reached(" ")));

        assertThat(failureOf(() -> directory.reachable(WEB, TOKEN, null, null)).kind())
                .isEqualTo(Kind.FAILED);
    }

    @Test
    void aRepositoryWhoseVisibilityForgejoDoesNotSayFailsThePage() {
        forge.answer(
                "reachable",
                List.of(
                        FakeForgejo.make(
                                Repository.class,
                                "fullName",
                                "acme/app",
                                "cloneUrl",
                                WEB + "acme/app.git")));

        assertThat(failureOf(() -> directory.reachable(WEB, TOKEN, null, null)).kind())
                .as("a private repository is never shown as public")
                .isEqualTo(Kind.FAILED);
    }

    // --- installation ---

    @Test
    void installationsAreNotServedAndNothingIsAsked() {
        final DirectoryFailure failure = failureOf(() -> directory.installation(WEB, TOKEN));

        assertThat(failure.kind()).isEqualTo(Kind.NOT_SUPPORTED);
        assertThat(failure.function()).isEqualTo("installation");
        assertThat(forge.calls()).isEmpty();
    }

    // --- revision ---

    @Test
    void theRevisionIsTheNewestCommitOfTheDefaultBranch() {
        forge.answer(
                "commits:acme/app",
                List.of(
                        FakeForgejo.make(Commit.class, "sha", SHA),
                        FakeForgejo.make(Commit.class, "sha", "d".repeat(40))));

        assertThat(directory.revision(WEB, TOKEN, "git@git.example:acme/app.git")).isEqualTo(SHA);
        assertThat(directory.revision(WEB, TOKEN, "https://git.example/acme/app")).isEqualTo(SHA);
        assertThat(forge.asked()).allMatch(line -> line.equals("commits page 1 limit 1"));
    }

    /** Harm: a host's own forge takes a credential and then cannot be asked for its repository. */
    @ParameterizedTest
    @ValueSource(
            strings = {"http://127.0.0.1:3000/", "http://[::1]:3000/", "http://localhost:3000/"})
    void aRepositoryOfAForgejoOnTheLoopbackIsAnsweredOverHttp(final String web) {
        forge.answer("commits:acme/app", List.of(FakeForgejo.make(Commit.class, "sha", SHA)));

        assertThat(directory.revision(web, TOKEN, web + "acme/app.git")).isEqualTo(SHA);
    }

    @Test
    void anEmptyRepositoryHasNoRevision() {
        forge.answer("commits:acme/app", List.of());
        forge.answer("commits:acme/bare", ForgejoException.refused(409, "Git Repository is empty"));

        assertThat(directory.revision(WEB, TOKEN, "git@git.example:acme/app.git")).isNull();
        assertThat(directory.revision(WEB, TOKEN, "git@git.example:acme/bare.git")).isNull();
    }

    @Test
    void aMissingRepositoryIsNoSuchRepository() {
        forge.answer("commits:acme/none", new Failure(FailureKind.NOT_FOUND));

        assertThat(
                        failureOf(
                                        () ->
                                                directory.revision(
                                                        WEB,
                                                        TOKEN,
                                                        "git@git.example:acme/none.git"))
                                .kind())
                .isEqualTo(Kind.NO_SUCH_REPOSITORY);
    }

    @Test
    void anAddressNoRepositoryHasIsRefusedBeforeAnyRequest() {
        assertThat(failureOf(() -> directory.revision(WEB, TOKEN, "acme/app")).kind())
                .isEqualTo(Kind.FAILED);
        assertThat(forge.calls()).isEmpty();
    }

    @Test
    void anAddressOnAnotherHostIsRefusedBeforeAnyRequest() {
        for (String foreign :
                List.of(
                        "https://evil.example/acme/app",
                        "https://git.example.evil.example/acme/app",
                        "git@evil.example:acme/app.git",
                        "ssh://git@evil.example:2222/acme/app")) {
            assertThat(failureOf(() -> directory.revision(WEB, TOKEN, foreign)).kind())
                    .isEqualTo(Kind.FAILED);
        }
        assertThat(forge.calls()).isEmpty();
    }

    // --- failures ---

    @ParameterizedTest
    @EnumSource(FailureKind.class)
    void everyFailureKindIsNamedWithTheForgesAnswerBehindIt(FailureKind failed) {
        forge.answer("commits:acme/app", new Failure(failed, Duration.ofSeconds(30)));

        final DirectoryFailure failure =
                failureOf(() -> directory.revision(WEB, TOKEN, "git@git.example:acme/app.git"));

        final Kind expected =
                switch (failed) {
                    case RATE_LIMITED -> Kind.RATE_LIMITED;
                    case CREDENTIAL_REFUSED -> Kind.CREDENTIAL_REFUSED;
                    case NOT_FOUND -> Kind.NO_SUCH_REPOSITORY;
                    case UNAVAILABLE, WRITE_OUTCOME_UNKNOWN -> Kind.UNREACHABLE;
                    case MALFORMED, REFUSED -> Kind.FAILED;
                };
        assertThat(failure.kind()).isEqualTo(expected);
        assertThat(failure).as("what the client threw, for the log").cause().isNotNull();
        if (failed == FailureKind.WRITE_OUTCOME_UNKNOWN) {
            assertThat(failure).as("no answer came").hasMessage("Forgejo did not answer");
        } else {
            assertThat(failure)
                    .as("the status and the forge's words")
                    .hasMessageContaining(": HTTP ")
                    .hasMessageContaining("(Forgejo refused the call made with ***)");
        }
        if (failed == FailureKind.RATE_LIMITED) {
            assertThat(failure.retryAfter()).isPositive();
        }
    }

    @Test
    void everyCallEndsWithinItsOwnLength() {
        forge.answer("commits:acme/app", List.of());

        directory.revision(WEB, TOKEN, "git@git.example:acme/app.git");

        assertThat(forge.calls().getFirst().deadline())
                .isEqualTo(Instant.parse("2026-01-01T00:00:30Z"));
    }

    @Test
    void keyPagesThatNeverEndAreStoppedAtTheBound() {
        forge.answer(
                "keys:ann", new org.fuin.porelo.forge.forgejo.Page<PublicKey>(List.of(), true));

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () ->
                        assertThat(
                                        failureOf(
                                                        () ->
                                                                directory.keys(
                                                                        WEB,
                                                                        TOKEN,
                                                                        "ann",
                                                                        KeyKind.AUTHENTICATION))
                                                .kind())
                                .isEqualTo(Kind.FAILED));
        assertThat(forge.asked())
                .as("2,000 keys at 50 a page are read before the list is given up")
                .hasSize(40);
    }

    @Test
    void aNameNoForgeTakesIsRefusedOnEveryMethodBeforeAnyRequest() {
        final String bad = "../x";
        final List<Runnable> calls =
                List.of(
                        () -> directory.profile(WEB, TOKEN, bad),
                        () -> directory.keys(WEB, TOKEN, bad, KeyKind.AUTHENTICATION),
                        () -> directory.keys(WEB, null, bad, KeyKind.AUTHENTICATION),
                        () -> directory.membership(WEB, TOKEN, bad, null),
                        () -> directory.membership(WEB, TOKEN, "acme", bad),
                        () -> directory.reach(WEB, TOKEN, bad, "app"),
                        () -> directory.reach(WEB, TOKEN, "acme", bad),
                        () -> directory.repositories(WEB, TOKEN, bad, null),
                        () ->
                                directory.revision(
                                        WEB, TOKEN, "git@git.example:" + bad + "/app.git"));
        for (Runnable call : calls) {
            assertThat(failureOf(call).kind()).isEqualTo(Kind.FAILED);
        }
        assertThat(forge.calls()).isEmpty();
    }

    @Test
    void anInstanceAddressNoneIsRefusedOnEveryMethodBeforeAnyRequest() {
        final String bad = "https://git.example/api/v1/";
        final List<Runnable> calls =
                List.of(
                        () -> directory.profile(bad, TOKEN, "ann"),
                        () -> directory.keys(bad, TOKEN, "ann", KeyKind.AUTHENTICATION),
                        () -> directory.keys(bad, null, "ann", KeyKind.AUTHENTICATION),
                        () -> directory.membership(bad, TOKEN, "acme", null),
                        () -> directory.reach(bad, TOKEN, "acme", "app"),
                        () -> directory.repositories(bad, TOKEN, "acme", null),
                        () -> directory.revision(bad, TOKEN, "git@git.example:acme/app.git"));
        for (Runnable call : calls) {
            assertThat(failureOf(call).kind()).isEqualTo(Kind.FAILED);
        }
        assertThat(forge.calls()).isEmpty();
    }
}
