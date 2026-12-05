package org.fuin.porelo.build.forgejo.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.build.api.SignInGrant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ForgejoSignInTest {

    @Test
    void anInstanceIsAskedForTheBrowserGrantAtItsWebRoot() {
        final SignInGrant grant =
                ForgejoSignIn.grant("https://forge.example.test/", "fixture-client-id");

        assertThat(grant.kind()).isEqualTo(SignInGrant.Kind.BROWSER);
        assertThat(grant.authorizationUrl())
                .isEqualTo("https://forge.example.test/login/oauth/authorize");
        assertThat(grant.tokenUrl())
                .isEqualTo("https://forge.example.test/login/oauth/access_token");
        assertThat(grant.clientId()).isEqualTo("fixture-client-id");
        assertThat(grant.scopes()).isEqualTo("write:repository read:user");
    }

    @Test
    void anInstanceUnderAPrefixAndPortKeepsBothAndNamesNoClientWhenGivenNone() {
        final SignInGrant grant = ForgejoSignIn.grant("https://Forge.example.test:3443/git", null);

        assertThat(grant.authorizationUrl())
                .isEqualTo("https://forge.example.test:3443/git/login/oauth/authorize");
        assertThat(grant.clientId()).isNull();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {"http://127.0.0.1:3000/", "http://localhost:3000/", "http://[::1]:3000/"})
    void aLoopbackInstanceMayBeAskedOverHttp(final String api) {
        assertThat(ForgejoSignIn.grant(api, "fixture-client-id").tokenUrl())
                .isEqualTo(api + "login/oauth/access_token");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "forge.example.test",
                "http://forge.example.test/",
                "https://forge.example.test/api/v1",
                "https://forge.example.test/git//",
                "https://forge.example.test/git/../",
                "https://forge.example.test/%2e%2e/",
                "https://user@forge.example.test/",
                "https://forge.example.test/?next=https://elsewhere.test/",
                "https://forge.example.test/#elsewhere.test",
                "https://forge.example.test\\@elsewhere.test/",
                "HTTPS://forge.example.test/",
                "https://forge.example.test./",
                "https://forge.example.test:0/",
                "https://forge.example.test:70000/"
            })
    void anythingButAnInstancesWebRootIsRefusedAsTheApi(final String api) {
        assertThatThrownBy(() -> ForgejoSignIn.grant(api, "fixture-client-id"))
                .isInstanceOf(ForgejoReviewReader.InvalidArgument.class);
    }
}
