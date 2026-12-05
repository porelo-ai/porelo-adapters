package org.fuin.porelo.build.github.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.build.api.SignInGrant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitHubSignInTest {

    @Test
    void githubComIsAskedForTheDeviceGrantAtItsWebHostWithPorelosOwnApp() {
        final SignInGrant grant = GitHubSignIn.grant("https://github.com/", null);

        assertThat(grant.kind()).isEqualTo(SignInGrant.Kind.DEVICE);
        assertThat(grant.authorizationUrl()).isEqualTo("https://github.com/login/device/code");
        assertThat(grant.tokenUrl()).isEqualTo("https://github.com/login/oauth/access_token");
        assertThat(grant.clientId()).isEqualTo("Iv23likeZdwz8w0pG8kw");
        assertThat(grant.scopes()).isEmpty();
        assertThat(GitHubSignIn.grant("https://github.com/", "fixture-client-id").clientId())
                .as("a client id the person's settings name wins over the shipped App")
                .isEqualTo("fixture-client-id");
    }

    @Test
    void anEnterpriseServerKeepsItsHostAndPortAndNamesNoClientWhenGivenNone() {
        final SignInGrant grant = GitHubSignIn.grant("https://GHE.example.test:8443", null);

        assertThat(grant.authorizationUrl())
                .isEqualTo("https://ghe.example.test:8443/login/device/code");
        assertThat(grant.tokenUrl())
                .isEqualTo("https://ghe.example.test:8443/login/oauth/access_token");
        assertThat(grant.clientId()).isNull();
    }

    @Test
    void githubComMayBeSpelledInCapitalsAndAnIpv6HostKeepsItsBrackets() {
        assertThat(GitHubSignIn.grant("https://GITHUB.COM/", null).tokenUrl())
                .isEqualTo("https://github.com/login/oauth/access_token");
        assertThat(GitHubInstance.restBase("https://GitHub.com/"))
                .isEqualTo("https://api.github.com");
        assertThat(GitHubInstance.restBase("https://[fd00::1]:8443/"))
                .isEqualTo("https://[fd00::1]:8443/api/v3");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "github.com",
                "http://github.com/",
                "https://api.github.com/",
                "https://ghe.example.test/api/v3",
                "https://ghe.example.test/login/",
                "https://user@github.com/",
                "https://github.com/?next=https://elsewhere.test/",
                "https://github.com/#elsewhere.test",
                "https://github.com\\@elsewhere.test/",
                "https://elsewhere.test%2f@github.com/",
                "HTTPS://github.com/",
                "https://github.com:443/",
                "https://github.com./",
                "https://gist.github.com/",
                "https://ghe.example.test:0/",
                "https://ghe.example.test:70000/"
            })
    void anythingButAnInstancesWebAddressIsRefusedAsTheApi(final String api) {
        assertThatThrownBy(() -> GitHubSignIn.grant(api, "fixture-client-id"))
                .isInstanceOf(GitHubReview.InvalidArgument.class)
                .hasMessageStartingWith("api");
    }
}
