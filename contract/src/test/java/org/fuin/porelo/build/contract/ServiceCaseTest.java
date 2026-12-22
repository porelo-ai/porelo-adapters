package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;

class ServiceCaseTest {

    /**
     * Harm: a token added to a sign-in leaves for a forge before the person signed in, and hides an
     * adapter that wrongly needs one.
     */
    @Test
    void aSignInGetsNoTokenAndKeepsTheAddressItsCaseNames() throws Exception {
        final FakedInstance forge = FakedInstance.fresh();
        final List<ServiceCase> signIns =
                ServiceCase.all().stream().filter(each -> each.method().equals("SignIn")).toList();
        assertThat(signIns).as("the published sign-in cases").isNotEmpty();
        for (final ServiceCase signIn : signIns) {
            assertThat(signIn.call(forge))
                    .as("%s is sent as the case names it", signIn.name())
                    .isEqualTo(
                            ServiceCase.object(
                                    Json.parseExact(
                                            forge.substitute(Json.write(signIn.parameters())))))
                    .doesNotContainKey("token");
        }
    }

    /**
     * Harm: a case of one service runs, or is left out, by what an adapter serves of another, so an
     * untested function passes as tested.
     */
    @Test
    void aMethodOfTwoContractsNeedsTheFunctionOfItsOwn() throws Exception {
        assertThat(ServiceCase.function(HeldContracts.of("review"), "Comments", Map.of()))
                .as("a review's comments belong to reading it")
                .isEqualTo("read");
        assertThat(ServiceCase.function(HeldContracts.of("issues"), "Comments", Map.of()))
                .as("an issue's comments are a function of their own")
                .isEqualTo("comments");
    }

    @Test
    void everyPublishedServiceCaseIsRegistered() throws Exception {
        final List<ServiceCase> cases = ServiceCase.all();
        assertThat(cases)
                .as("publishing a case must also register the guard for consuming adapters")
                .extracting(ServiceCase::name)
                .containsExactly(
                        "comments-lines",
                        "comments-pending",
                        "comments-held-bidi",
                        "comments-held-zero-width",
                        "comments-cut-off",
                        "comments-outside-profile",
                        "post-line",
                        "post-mention",
                        "post-suggestion",
                        "post-bidi",
                        "post-zero-width",
                        "post-general",
                        "post-file",
                        "post-other-pull-request",
                        "post-lost-answer",
                        "resolve-open",
                        "resolve-already-resolved",
                        "resolve-unknown-complete",
                        "resolve-unknown-partial",
                        "resolve-lost-answer",
                        "token-refused",
                        "token-error",
                        "pull-request-opened",
                        "pull-request-open",
                        "pull-request-refused",
                        "pull-request-opened-github",
                        "pull-request-open-github",
                        "pull-request-refused-github",
                        "sign-in-github",
                        "sign-in-github-no-client",
                        "account-github",
                        "account-refused-github",
                        "account-no-account-github",
                        "sign-in-forgejo",
                        "sign-in-forgejo-no-client",
                        "sign-in-refused-github",
                        "sign-in-refused-forgejo",
                        "account-forgejo",
                        "account-refused-forgejo",
                        "account-no-account-forgejo",
                        "list-pull-requests-github",
                        "list-pull-requests-refused-github",
                        "list-pull-requests-missing-github",
                        "close-pull-request-github",
                        "close-pull-request-lost-answer-github",
                        "fork-github",
                        "fork-rate-limited-github",
                        "fork-missing-github",
                        "list-pull-requests-forgejo",
                        "list-pull-requests-refused-forgejo",
                        "list-pull-requests-missing-forgejo",
                        "close-pull-request-forgejo",
                        "close-pull-request-lost-answer-forgejo",
                        "fork-forgejo",
                        "fork-rate-limited-forgejo",
                        "fork-missing-forgejo",
                        "profile-github",
                        "profile-forgejo",
                        "profile-missing-github",
                        "profile-missing-forgejo",
                        "profile-without-token-github",
                        "profile-without-token-forgejo",
                        "keys-github",
                        "keys-forgejo",
                        "keys-signing-github",
                        "keys-signing-forgejo",
                        "keys-missing-github",
                        "keys-missing-forgejo",
                        "membership-github",
                        "membership-forgejo",
                        "membership-refused-github",
                        "membership-refused-forgejo",
                        "reach-github",
                        "reach-forgejo",
                        "installation-github",
                        "repositories-forgejo",
                        "repositories-missing-forgejo",
                        "revision-github",
                        "revision-forgejo",
                        "revision-missing-github",
                        "revision-missing-forgejo",
                        "revision-rate-limited-github",
                        "revision-rate-limited-forgejo",
                        "deploy-keys-github",
                        "deploy-keys-forgejo",
                        "deploy-keys-refused-github",
                        "deploy-keys-refused-forgejo",
                        "deploy-keys-missing-github",
                        "deploy-keys-missing-forgejo",
                        "deploy-keys-rate-limited-github",
                        "deploy-keys-rate-limited-forgejo",
                        "add-deploy-key-github",
                        "add-deploy-key-forgejo",
                        "add-deploy-key-lost-answer-github",
                        "add-deploy-key-lost-answer-forgejo",
                        "remove-deploy-key-github",
                        "remove-deploy-key-forgejo",
                        "create-repository-github",
                        "create-repository-forgejo",
                        "create-repository-other-visibility-github",
                        "create-repository-other-visibility-forgejo",
                        "create-repository-not-empty-github",
                        "create-repository-not-empty-forgejo",
                        "create-repository-missing-organization-github",
                        "create-repository-missing-organization-forgejo",
                        "fork-lost-answer-github",
                        "fork-existing-github",
                        "fork-renamed-github",
                        "close-pull-request-missing-github",
                        "close-pull-request-already-closed-github",
                        "list-pull-requests-rate-limited-github",
                        "membership-missing-organization-github",
                        "membership-none-github",
                        "reach-refused-github",
                        "reach-missing-github",
                        "revision-empty-github",
                        "add-deploy-key-existing-github",
                        "remove-deploy-key-already-gone-github",
                        "create-repository-existing-github",
                        "fork-lost-answer-forgejo",
                        "fork-existing-forgejo",
                        "fork-renamed-forgejo",
                        "close-pull-request-missing-forgejo",
                        "close-pull-request-already-closed-forgejo",
                        "list-pull-requests-rate-limited-forgejo",
                        "membership-missing-organization-forgejo",
                        "membership-none-forgejo",
                        "reach-refused-forgejo",
                        "reach-missing-forgejo",
                        "revision-empty-forgejo",
                        "add-deploy-key-existing-forgejo",
                        "remove-deploy-key-already-gone-forgejo",
                        "create-repository-existing-forgejo",
                        "profile-refused-forgejo",
                        "keys-refused-forgejo",
                        "installation-none-github",
                        "repositories-second-page-forgejo",
                        "pull-request-origin-github",
                        "list-pull-requests-fork-gone-github",
                        "pull-request-of-from-github",
                        "pull-request-opened-fork-github",
                        "pull-request-opened-renamed-fork-github",
                        "pull-request-unforked-github",
                        "close-pull-request-comment-github",
                        "close-pull-request-comment-posted-github",
                        "close-pull-request-closed-comment-github",
                        "close-pull-request-comment-lost-answer-github",
                        "pull-request-origin-forgejo",
                        "list-pull-requests-fork-gone-forgejo",
                        "pull-request-of-from-forgejo",
                        "pull-request-opened-fork-forgejo",
                        "pull-request-opened-renamed-fork-forgejo",
                        "pull-request-unforked-forgejo",
                        "close-pull-request-comment-forgejo",
                        "close-pull-request-comment-posted-forgejo",
                        "close-pull-request-closed-comment-forgejo",
                        "close-pull-request-comment-lost-answer-forgejo",
                        "reachable-github",
                        "reachable-search-github",
                        "reachable-refused-github",
                        "reachable-second-page-github",
                        "reachable-forgejo",
                        "reachable-search-forgejo",
                        "reachable-refused-forgejo",
                        "reachable-second-page-forgejo");
        assertThat(cases)
                .as("a case holds no forge exchange: a faked client answers it")
                .allSatisfy(test -> assertThat(test.forge()).isIn("github", "forgejo"));
        assertThat(cases)
                .as("a case names the review, directory, administration or issues service")
                .allSatisfy(
                        test ->
                                assertThat(test.service())
                                        .isIn("review", "directory", "admin", "issues"));
        assertThat(cases)
                .as("every function of the new services has a case, for each forge")
                .extracting(ServiceCase::forge, ServiceCase::function)
                .contains(
                        tuple("github", "list"),
                        tuple("github", "close"),
                        tuple("github", "fork"),
                        tuple("github", "profile"),
                        tuple("github", "keys"),
                        tuple("github", "membership"),
                        tuple("github", "reach"),
                        tuple("github", "reachable"),
                        tuple("github", "installation"),
                        tuple("github", "revision"),
                        tuple("github", "deploy-keys"),
                        tuple("github", "repository-create"),
                        tuple("forgejo", "list"),
                        tuple("forgejo", "close"),
                        tuple("forgejo", "fork"),
                        tuple("forgejo", "profile"),
                        tuple("forgejo", "keys"),
                        tuple("forgejo", "membership"),
                        tuple("forgejo", "reach"),
                        tuple("forgejo", "reachable"),
                        tuple("forgejo", "repositories"),
                        tuple("forgejo", "revision"),
                        tuple("forgejo", "deploy-keys"),
                        tuple("forgejo", "repository-create"));
    }
}
