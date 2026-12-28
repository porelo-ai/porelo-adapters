package org.fuin.porelo.build.github.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.fuin.porelo.build.api.DirectoryReader.KeyKind;
import org.fuin.porelo.build.api.DirectoryReader.Role;
import org.fuin.porelo.build.api.ReachableRepository;
import org.fuin.porelo.build.api.TokenReach;
import org.fuin.porelo.build.api.TokenReach.State;
import org.fuin.porelo.build.github.FakeGitHub;
import org.fuin.porelo.build.github.Models;
import org.fuin.porelo.build.http.directory.DirectoryFailure;
import org.fuin.porelo.build.http.directory.DirectoryFailure.Kind;
import org.fuin.porelo.forge.github.FailureKind;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.Page;
import org.fuin.porelo.forge.github.model.AppsListReposAccessibleToInstallation200ResponseRepositoriesInner;
import org.fuin.porelo.forge.github.model.Commit;
import org.fuin.porelo.forge.github.model.OrgMembership;
import org.fuin.porelo.forge.github.model.PublicUser;
import org.fuin.porelo.forge.github.model.Repository;
import org.fuin.porelo.forge.github.model.RepositoryPermissions;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.fuin.porelo.forge.github.model.SshSigningKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GitHubDirectoryTest {

    private static final String WEB = "https://github.com/";

    private static final String TOKEN = "ghp_secret-token-value";

    private static final String SHA = "a".repeat(40);

    private static final String KEY =
            "AAAAC3NzaC1lZDI1NTE5AAAAIOnlyKeyBytes0123456789abcdefghijklmnop";

    private final FakeGitHub forge = new FakeGitHub(WEB);

    private final GitHubDirectory directory =
            new GitHubDirectory(
                    web -> forge,
                    Duration.ofSeconds(30),
                    Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

    private static Kind kindOf(Runnable call) {
        try {
            call.run();
        } catch (DirectoryFailure failure) {
            return failure.kind();
        }
        throw new AssertionError("no failure");
    }

    private static OrgMembership membership(
            OrgMembership.StateEnum state, OrgMembership.RoleEnum role) {
        return Models.of(OrgMembership.class, "state", state, "role", role);
    }

    // --- profile ---

    @Test
    void profileShowsWhatGitHubShowsAndLeavesOutBlanks() {
        forge.profiles.put(
                "octo", Models.of(PublicUser.class, "login", "octo", "name", "Octo", "email", " "));

        final var profile = directory.profile(WEB, null, "octo");

        assertThat(profile.login()).isEqualTo("octo");
        assertThat(profile.name()).isEqualTo("Octo");
        assertThat(profile.email()).isNull();
        assertThat(forge.calls("profile")).hasSize(1);
    }

    @Test
    void profileOfAnUnknownLoginIsNoSuchAccount() {
        assertThat(kindOf(() -> directory.profile(WEB, null, "nobody")))
                .isEqualTo(Kind.NO_SUCH_ACCOUNT);
    }

    @Test
    void anAddressOfAnotherShapeIsRefusedBeforeAnyRequest() {
        assertThat(kindOf(() -> directory.profile("https://api.github.com/", null, "octo")))
                .isEqualTo(Kind.FAILED);
        assertThat(kindOf(() -> directory.profile(WEB, null, "../octo"))).isEqualTo(Kind.FAILED);
        assertThat(forge.calls).isEmpty();
    }

    // --- keys ---

    @Test
    void authenticationKeysComeFromTheKeyPageKeepingOnlyEd25519WithoutCommentsAndRepeats() {
        forge.keyPages.put(
                "octo",
                List.of(
                        "ssh-rsa AAAAB3 old",
                        "ssh-ed25519 " + KEY + " laptop",
                        "ssh-ed25519 " + KEY + " again"));

        assertThat(directory.keys(WEB, null, "octo", KeyKind.AUTHENTICATION))
                .containsExactly("ssh-ed25519 " + KEY);
        assertThat(forge.calls("plainKeys")).hasSize(1);
        assertThat(forge.calls("userKeys")).isEmpty();
        assertThat(forge.calls("signingKeys")).isEmpty();
    }

    /** Harm: a list cut short reads as a host that changed or dropped a key. */
    @Test
    void aHostKeyOfAnotherFormFailsTheWholeAnswer() {
        for (final String odd :
                List.of(
                        "ssh-ed25519",
                        "ssh-ed25519 AAAA\nevil ssh-rsa BBBB",
                        "* ssh-rsa AAAA",
                        "")) {
            forge.hostKeys = List.of("ssh-ed25519 AAAA", odd);
            assertThatThrownBy(() -> directory.hostKeys(WEB))
                    .as("the key '%s'", odd)
                    .isInstanceOf(DirectoryFailure.class);
        }
    }

    @Test
    void signingKeysComeFromTheSigningList() {
        forge.signing.put(
                "octo",
                List.of(
                        new Page<>(
                                List.of(
                                        Models.of(
                                                SshSigningKey.class,
                                                "key",
                                                "ssh-ed25519 " + KEY + " signer")),
                                false)));

        assertThat(directory.keys(WEB, null, "octo", KeyKind.SIGNING))
                .containsExactly("ssh-ed25519 " + KEY);
        assertThat(forge.calls("plainKeys")).isEmpty();
    }

    @Test
    void keysOfAnUnknownLoginAreNoSuchAccount() {
        assertThat(kindOf(() -> directory.keys(WEB, null, "nobody", KeyKind.AUTHENTICATION)))
                .isEqualTo(Kind.NO_SUCH_ACCOUNT);
    }

    @Test
    void endlessSigningKeyPagesAreNotReadWithoutEnd() {
        final List<Page<SshSigningKey>> endless = new ArrayList<>();
        for (int page = 0; page < 30; page++) {
            endless.add(new Page<>(List.of(), true));
        }
        forge.signing.put("octo", endless);

        org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(
                Duration.ofSeconds(10),
                () ->
                        assertThat(kindOf(() -> directory.keys(WEB, null, "octo", KeyKind.SIGNING)))
                                .isEqualTo(Kind.FAILED));
        assertThat(forge.calls("signingKeys")).hasSize(20);
    }

    // --- membership ---

    @Test
    void anActiveAdminIsOwnerAndAnotherActiveMemberIsMember() {
        forge.memberships.put(
                "acme/ann",
                membership(OrgMembership.StateEnum.ACTIVE, OrgMembership.RoleEnum.ADMIN));
        forge.memberships.put(
                "acme/bob",
                membership(OrgMembership.StateEnum.ACTIVE, OrgMembership.RoleEnum.MEMBER));
        forge.memberships.put(
                "acme/cy",
                membership(OrgMembership.StateEnum.PENDING, OrgMembership.RoleEnum.ADMIN));

        assertThat(directory.membership(WEB, TOKEN, "acme", "ann")).isEqualTo(Role.OWNER);
        assertThat(directory.membership(WEB, TOKEN, "acme", "bob")).isEqualTo(Role.MEMBER);
        assertThat(directory.membership(WEB, TOKEN, "acme", "cy")).isEqualTo(Role.NONE);
    }

    @Test
    void withNoLoginTheTokensOwnMembershipIsAsked() {
        forge.ownMemberships.put(
                "acme", membership(OrgMembership.StateEnum.ACTIVE, OrgMembership.RoleEnum.ADMIN));

        assertThat(directory.membership(WEB, TOKEN, "acme", null)).isEqualTo(Role.OWNER);
        assertThat(forge.calls("orgMembership")).isEmpty();
    }

    @Test
    void withNoLoginAnOwnMembershipGitHubDoesNotShowIsNoSuchOrganizationNotNone() {
        assertThat(kindOf(() -> directory.membership(WEB, TOKEN, "other", null)))
                .isEqualTo(Kind.NO_SUCH_ORGANIZATION);
    }

    @Test
    void anOrganizationGitHubAnswers404ForIsNoSuchOrganization() {
        forge.failing.put("orgMembership", GitHubException.of(FailureKind.NOT_FOUND, "no", null));

        assertThat(kindOf(() -> directory.membership(WEB, TOKEN, "nowhere", "ann")))
                .isEqualTo(Kind.NO_SUCH_ORGANIZATION);
    }

    @Test
    void withNoLoginAnInstallationTokenOfTheOrganizationIsNone() {
        forge.failing.put(
                "membership",
                GitHubException.refused(403, "Resource not accessible by integration"));
        forge.installed.add(installed("Organization", "acme"));

        assertThat(directory.membership(WEB, TOKEN, "acme", null)).isEqualTo(Role.NONE);
    }

    @Test
    void aPermissionRefusalOfTheOwnMembershipIsNoAnswerNotCredentialRefused() {
        forge.failing.put(
                "membership",
                GitHubException.refused(403, "Resource not accessible by integration"));

        assertThat(catchFailure(() -> directory.membership(WEB, TOKEN, "acme", null)))
                .as("GitHub's words say which permission the token lacks")
                .hasMessage(
                        "the token cannot see the organization's members: HTTP 403 (Resource not"
                                + " accessible by integration)");
        assertThat(kindOf(() -> directory.membership(WEB, TOKEN, "acme", "ghost")))
                .isEqualTo(Kind.FAILED);
    }

    @Test
    void aRefusedTokenIsCredentialRefused() {
        forge.failing.put(
                "orgMembership", GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "no", null));

        assertThat(kindOf(() -> directory.membership(WEB, TOKEN, "acme", "ann")))
                .isEqualTo(Kind.CREDENTIAL_REFUSED);
    }

    @Test
    void anotherLoginUnseenIsNoneOnlyWhenTheTokenSeesEveryone() {
        forge.ownMemberships.put(
                "acme", membership(OrgMembership.StateEnum.ACTIVE, OrgMembership.RoleEnum.ADMIN));

        assertThat(directory.membership(WEB, TOKEN, "acme", "ghost")).isEqualTo(Role.NONE);
    }

    @Test
    void anotherLoginUnseenByAMemberTokenIsNoAnswer() {
        forge.ownMemberships.put(
                "acme", membership(OrgMembership.StateEnum.ACTIVE, OrgMembership.RoleEnum.MEMBER));

        assertThat(kindOf(() -> directory.membership(WEB, TOKEN, "acme", "ghost")))
                .isEqualTo(Kind.FAILED);
    }

    @Test
    void anInstallationTokenOfTheOrganizationSeesEveryone() {
        forge.failing.put(
                "membership",
                GitHubException.refused(403, "Resource not accessible by integration"));
        forge.installed.add(installed("Organization", "Acme"));

        assertThat(directory.membership(WEB, TOKEN, "acme", "ghost")).isEqualTo(Role.NONE);
    }

    @Test
    void anInstallationTokenOfAUserSeesNothingOfTheOrganization() {
        forge.failing.put(
                "membership",
                GitHubException.refused(403, "Resource not accessible by integration"));
        forge.installed.add(installed("User", "acme"));

        assertThat(kindOf(() -> directory.membership(WEB, TOKEN, "acme", "ghost")))
                .isEqualTo(Kind.FAILED);
    }

    private static AppsListReposAccessibleToInstallation200ResponseRepositoriesInner installed(
            String type, String owner) {
        return Models.of(
                AppsListReposAccessibleToInstallation200ResponseRepositoriesInner.class,
                "owner",
                Models.of(SimpleUser.class, "login", owner, "type", type));
    }

    @Test
    void aRateLimitWhileLookingIsNotABlindToken() {
        forge.failing.put(
                "membership",
                GitHubException.of(
                        FailureKind.RATE_LIMITED, "slow " + TOKEN, Duration.ofSeconds(7)));

        assertThat(kindOf(() -> directory.membership(WEB, TOKEN, "acme", "ghost")))
                .isEqualTo(Kind.RATE_LIMITED);
    }

    // --- reach ---

    private void organization() {
        forge.ownMemberships.put(
                "acme", membership(OrgMembership.StateEnum.ACTIVE, OrgMembership.RoleEnum.MEMBER));
        forge.user = Models.of(PublicUser.class, "login", "ann");
        forge.commitsOf.put("acme/app", List.of(Models.of(Commit.class, "sha", SHA)));
    }

    private List<State> states(List<TokenReach> reach) {
        return reach.stream().map(TokenReach::state).toList();
    }

    @Test
    void aClassicTokenWithEveryScopeIsReadyForEveryNeed() {
        organization();
        forge.scopesNamed = Optional.of(List.of("repo, workflow, read:org"));

        final var reach = directory.reach(WEB, TOKEN, "acme", "app");

        assertThat(reach)
                .extracting(r -> r.need().wire())
                .containsExactly("members", "administration", "contents", "workflows");
        assertThat(states(reach)).containsOnly(State.READY);
        assertThat(reach)
                .extracting(TokenReach::permission)
                .containsExactly("read:org", "repo", "repo", "workflow");
    }

    @Test
    void aClassicTokenWithNoScopeAtAllIsMissingEveryNeed() {
        organization();
        forge.scopesNamed = Optional.of(List.of(""));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app"))).containsOnly(State.MISSING);
    }

    @Test
    void aSingleSignOnRefusalIsUnknownNeverMissing() {
        organization();
        forge.failing.put(
                "deployKeys",
                GitHubException.refused(
                        403, "Resource protected by organization SAML enforcement"));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app")).get(1))
                .isEqualTo(State.UNKNOWN);
    }

    @Test
    void aSingleSignOnRefusalOfAMembershipIsNoAnswerNotCredentialRefused() {
        forge.failing.put(
                "orgMembership",
                GitHubException.refused(
                        403, "Resource protected by organization SAML enforcement"));
        forge.failing.put(
                "membership",
                GitHubException.refused(
                        403, "Resource protected by organization SAML enforcement"));

        assertThat(kindOf(() -> directory.membership(WEB, TOKEN, "acme", "ann")))
                .isEqualTo(Kind.FAILED);
    }

    @Test
    void aClassicTokenLackingAScopeIsMissingThatNeedAlone() {
        organization();
        forge.scopesNamed = Optional.of(List.of("repo"));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app")))
                .containsExactly(State.MISSING, State.READY, State.READY, State.MISSING);
    }

    @Test
    void aFineGrainedTokenIsToldByReadsAndLeavesWritesUnknown() {
        organization();

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app")))
                .containsExactly(State.READY, State.UNKNOWN, State.UNKNOWN, State.UNKNOWN);
    }

    @Test
    void aRefusedTokenOnTheAccountReadIsCredentialRefusedNotFourUnknowns() {
        organization();
        forge.failing.put(
                "user", GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "refused", null));

        assertThat(kindOf(() -> directory.reach(WEB, TOKEN, "acme", "app")))
                .isEqualTo(Kind.CREDENTIAL_REFUSED);
    }

    @Test
    void aRateLimitOnTheAccountReadSaysNothingOfTheReach() {
        organization();
        forge.failing.put(
                "user",
                GitHubException.of(FailureKind.RATE_LIMITED, "slow", Duration.ofSeconds(3)));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app"))).containsOnly(State.UNKNOWN);
    }

    @Test
    void aReadRefusedForWantOfThePermissionIsMissing() {
        organization();
        forge.failing.put(
                "deployKeys",
                GitHubException.refused(403, "Resource not accessible by integration"));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app")))
                .containsExactly(State.READY, State.MISSING, State.UNKNOWN, State.UNKNOWN);
    }

    @Test
    void aRefusedTokenIsNotAMissingPermission() {
        organization();
        forge.failing.put(
                "deployKeys", GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "no", null));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app")).get(1))
                .isEqualTo(State.UNKNOWN);
    }

    @Test
    void aRateLimitOrAFaultIsUnknownNeverMissing() {
        organization();
        forge.scopesNamed = Optional.of(List.of("repo, workflow, read:org"));
        forge.failing.put(
                "deployKeys",
                GitHubException.of(FailureKind.RATE_LIMITED, "slow", Duration.ofSeconds(5)));
        forge.failing.put("commits", GitHubException.of(FailureKind.UNAVAILABLE, "down", null));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app")))
                .containsExactly(State.READY, State.UNKNOWN, State.UNKNOWN, State.UNKNOWN);
    }

    @Test
    void anEmptyRepositoryIsAReadGranted() {
        organization();
        forge.scopesNamed = Optional.of(List.of("repo, workflow, read:org"));
        forge.failing.put("commits", GitHubException.refused(409, "Git Repository is empty"));

        assertThat(states(directory.reach(WEB, TOKEN, "acme", "app")))
                .containsExactly(State.READY, State.READY, State.READY, State.READY);
    }

    @Test
    void aTokenGitHubWillNotNameLeavesEveryNeedUnknown() {
        final var reach = directory.reach(WEB, TOKEN, "acme", "app");

        assertThat(states(reach)).containsOnly(State.UNKNOWN);
        assertThat(reach).hasSize(4);
        assertThat(forge.calls("membership")).isEmpty();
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
        return Models.of(Repository.class, named.toArray());
    }

    @Test
    void whatTheTokenReachesIsAnsweredWithWhatTheForgeSaysAndNothingGuessed() {
        forge.reached.add(
                reached(
                        "acme/app",
                        "sshUrl",
                        "git@forge:acme/app.git",
                        "defaultBranch",
                        "main",
                        "_private",
                        true,
                        "permissions",
                        Models.of(RepositoryPermissions.class, "push", false)));
        forge.reached.add(reached("ann/bare", "sshUrl", "", "defaultBranch", ""));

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
    void aHundredAndTwentySevenReachableRepositoriesTakeTwoRequests() {
        for (int index = 0; index < 127; index++) {
            forge.reached.add(reached("acme/r" + index));
        }

        final var first = directory.reachable(WEB, TOKEN, null, null);
        final var last = directory.reachable(WEB, TOKEN, null, first.cursor());

        assertThat(first.repositories()).hasSize(100);
        assertThat(first.cursor()).isEqualTo("2");
        assertThat(last.repositories()).hasSize(27);
        assertThat(last.repositories().getLast().fullName()).isEqualTo("acme/r126");
        assertThat(last.cursor()).as("nothing is left after the second request").isNull();
    }

    @Test
    void aSearchKeepsMatchingNamesAndAnEmptyPageStillNamesTheNext() {
        for (int index = 0; index < 101; index++) {
            forge.reached.add(reached("acme/r" + index));
        }

        final var first = directory.reachable(WEB, TOKEN, "ACME/R100", null);
        final var last = directory.reachable(WEB, TOKEN, "ACME/R100", first.cursor());

        assertThat(first.repositories()).isEmpty();
        assertThat(first.cursor()).as("the caller must not stop here").isEqualTo("2");
        assertThat(last.repositories()).extracting("fullName").containsExactly("acme/r100");
    }

    @Test
    void aReachableCursorThisAdapterDidNotGiveIsRefusedBeforeAnyRequest() {
        for (final String cursor : List.of("", "0", "-1", "../x", "1000000")) {
            assertThat(kindOf(() -> directory.reachable(WEB, TOKEN, null, cursor)))
                    .as(cursor)
                    .isEqualTo(Kind.FAILED);
        }
        assertThat(forge.calls).isEmpty();
    }

    @Test
    void aRefusedTokenReachesNothingAndIsNotNamed() {
        forge.failing.put(
                "userRepositories",
                GitHubException.of(FailureKind.CREDENTIAL_REFUSED, "no ***", null));

        assertThatThrownBy(() -> directory.reachable(WEB, TOKEN, null, null))
                .isInstanceOfSatisfying(
                        DirectoryFailure.class,
                        failure -> assertThat(failure.kind()).isEqualTo(Kind.CREDENTIAL_REFUSED))
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void anInstallationTokenIsRefusedAndNeverAnsweredAsReachingNothing() {
        forge.failing.put(
                "userRepositories",
                GitHubException.refused(403, "Resource not accessible by integration"));

        assertThat(kindOf(() -> directory.reachable(WEB, TOKEN, null, null)))
                .isEqualTo(Kind.CREDENTIAL_REFUSED);
    }

    @Test
    void aReachableRepositoryWithoutANameFailsThePage() {
        forge.reached.add(reached(" "));

        assertThat(kindOf(() -> directory.reachable(WEB, TOKEN, null, null)))
                .isEqualTo(Kind.FAILED);
    }

    // --- repositories, installation ---

    @Test
    void repositoriesAreNotServedAndNothingIsAsked() {
        assertThatThrownBy(() -> directory.repositories(WEB, TOKEN, "acme", null))
                .isInstanceOfSatisfying(
                        DirectoryFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(Kind.NOT_SUPPORTED);
                            assertThat(failure.function()).isEqualTo("repositories");
                        });
        assertThat(forge.calls).isEmpty();
    }

    @Test
    void anInstallationSeesRepositoriesOrNone() {
        assertThat(directory.installation(WEB, TOKEN)).isFalse();

        forge.installed.add(installed("Organization", "acme"));

        assertThat(directory.installation(WEB, TOKEN)).isTrue();
        assertThat(forge.calls("installationRepositories").getFirst().arguments())
                .containsExactly(1, 1);
    }

    // --- revision ---

    @Test
    void theRevisionIsTheNewestCommitOfTheDefaultBranch() {
        forge.commitsOf.put(
                "acme/app",
                List.of(
                        Models.of(Commit.class, "sha", SHA),
                        Models.of(Commit.class, "sha", "b".repeat(40))));

        assertThat(directory.revision(WEB, TOKEN, "git@github.com:acme/app.git")).isEqualTo(SHA);
        assertThat(directory.revision(WEB, TOKEN, "https://github.com/acme/app")).isEqualTo(SHA);
        assertThat(directory.revision(WEB, TOKEN, "ssh://git@github.com/acme/app/")).isEqualTo(SHA);
        assertThat(forge.calls("commits").getFirst().arguments()).containsExactly(1, 1);
    }

    @Test
    void anEmptyRepositoryHasNoRevision() {
        forge.commitsOf.put("acme/app", List.of());
        forge.commitsOf.put("acme/bare", List.of());
        forge.failing.put("commits", GitHubException.refused(409, "Git Repository is empty"));

        assertThat(directory.revision(WEB, TOKEN, "git@github.com:acme/bare.git")).isNull();
        forge.failing.clear();
        assertThat(directory.revision(WEB, TOKEN, "git@github.com:acme/app.git")).isNull();
    }

    @Test
    void aMissingRepositoryIsNoSuchRepository() {
        assertThat(kindOf(() -> directory.revision(WEB, TOKEN, "git@github.com:acme/none.git")))
                .isEqualTo(Kind.NO_SUCH_REPOSITORY);
    }

    @Test
    void anAddressNoRepositoryHasIsRefusedBeforeAnyRequest() {
        assertThat(kindOf(() -> directory.revision(WEB, TOKEN, "acme/app"))).isEqualTo(Kind.FAILED);
        assertThat(kindOf(() -> directory.revision(WEB, TOKEN, "http://github.com/acme/app")))
                .isEqualTo(Kind.FAILED);
        assertThat(forge.calls).isEmpty();
    }

    @Test
    void anAddressOnAnotherHostIsRefusedBeforeAnyRequest() {
        for (String foreign :
                List.of(
                        "https://evil.example/acme/app",
                        "https://github.com.evil.example/acme/app",
                        "git@evil.example:acme/app.git",
                        "ssh://git@evil.example:2222/acme/app")) {
            assertThat(kindOf(() -> directory.revision(WEB, TOKEN, foreign)))
                    .isEqualTo(Kind.FAILED);
        }
        assertThat(forge.calls).isEmpty();
    }

    @Test
    void aCommitIdThatIsNoneIsNoAnswer() {
        forge.commitsOf.put("acme/app", List.of(Models.of(Commit.class, "sha", "HEAD")));

        assertThat(kindOf(() -> directory.revision(WEB, TOKEN, "git@github.com:acme/app.git")))
                .isEqualTo(Kind.FAILED);
    }

    // --- failures ---

    @ParameterizedTest
    @EnumSource(FailureKind.class)
    void everyFailureKindIsNamedWithTheForgesAnswerBehindIt(FailureKind failed) {
        forge.commitsOf.put("acme/app", List.of());
        forge.failing.put(
                "commits", GitHubException.of(failed, "said why", Duration.ofSeconds(30)));

        final DirectoryFailure failure =
                (DirectoryFailure)
                        catchFailure(
                                () ->
                                        directory.revision(
                                                WEB, TOKEN, "git@github.com:acme/app.git"));

        final Kind expected =
                switch (failed) {
                    case RATE_LIMITED -> Kind.RATE_LIMITED;
                    case CREDENTIAL_REFUSED -> Kind.CREDENTIAL_REFUSED;
                    case NOT_FOUND -> Kind.NO_SUCH_REPOSITORY;
                    case UNAVAILABLE, WRITE_OUTCOME_UNKNOWN -> Kind.UNREACHABLE;
                    case ATTACHMENT_NOT_SHOWN, MALFORMED, REFUSED -> Kind.FAILED;
                };
        assertThat(failure.kind()).isEqualTo(expected);
        assertThat(failure).as("what the client threw, for the log").cause().isNotNull();
        if (failed == FailureKind.WRITE_OUTCOME_UNKNOWN) {
            assertThat(failure).as("no answer came").hasMessage("GitHub did not answer");
        } else {
            assertThat(failure)
                    .as("the status and the forge's words")
                    .hasMessageContaining(": HTTP ")
                    .hasMessageContaining("(said why)");
        }
        if (failed == FailureKind.RATE_LIMITED) {
            assertThat(failure.retryAfter()).isPositive();
        }
    }

    private static Throwable catchFailure(Runnable call) {
        try {
            call.run();
        } catch (DirectoryFailure failure) {
            return failure;
        }
        throw new AssertionError("no failure");
    }

    @Test
    void everyCallEndsWithinItsOwnLength() {
        forge.commitsOf.put("acme/app", List.of());

        directory.revision(WEB, TOKEN, "git@github.com:acme/app.git");

        assertThat(forge.deadlines).containsExactly(Instant.parse("2026-01-01T00:00:30Z"));
    }

    @Test
    void aNameNoForgeTakesIsRefusedOnEveryMethodBeforeAnyRequest() {
        final String bad = "../x";
        final List<Runnable> calls =
                List.of(
                        () -> directory.profile(WEB, null, bad),
                        () -> directory.keys(WEB, null, bad, KeyKind.AUTHENTICATION),
                        () -> directory.keys(WEB, null, bad, KeyKind.SIGNING),
                        () -> directory.membership(WEB, TOKEN, bad, null),
                        () -> directory.membership(WEB, TOKEN, "acme", bad),
                        () -> directory.reach(WEB, TOKEN, bad, "app"),
                        () -> directory.reach(WEB, TOKEN, "acme", bad),
                        () -> directory.revision(WEB, TOKEN, "git@github.com:" + bad + "/app.git"));
        for (Runnable call : calls) {
            assertThat(kindOf(call)).isEqualTo(Kind.FAILED);
        }
        assertThat(forge.calls).isEmpty();
    }

    @Test
    void anInstanceAddressNoneIsRefusedOnEveryMethodBeforeAnyRequest() {
        final String bad = "https://api.github.com/";
        final List<Runnable> calls =
                List.of(
                        () -> directory.profile(bad, null, "octo"),
                        () -> directory.keys(bad, null, "octo", KeyKind.AUTHENTICATION),
                        () -> directory.membership(bad, TOKEN, "acme", null),
                        () -> directory.reach(bad, TOKEN, "acme", "app"),
                        () -> directory.installation(bad, TOKEN),
                        () -> directory.revision(bad, TOKEN, "git@github.com:acme/app.git"));
        for (Runnable call : calls) {
            assertThat(kindOf(call)).isEqualTo(Kind.FAILED);
        }
        assertThat(forge.calls).isEmpty();
    }
}
