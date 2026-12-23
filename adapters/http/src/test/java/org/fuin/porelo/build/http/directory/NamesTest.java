package org.fuin.porelo.build.http.directory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.fuin.porelo.build.http.RepositoryAddress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NamesTest {

    @ParameterizedTest
    @ValueSource(
            strings = {
                "git@forge.example:acme/app.git",
                "ssh://git@FORGE.example:2222/acme/app",
                "ssh://git@forge.example/acme/app.git/",
                "https://forge.example/acme/app",
                "https://forge.example/acme/app.git"
            })
    void aRepositoryAddressNamesItsOwnerAndName(String address) {
        final RepositoryAddress found = Names.repository(address, "https://forge.example/");

        assertThat(found.owner()).isEqualTo("acme");
        assertThat(found.name()).isEqualTo("app");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "acme/app",
                "http://forge.example/acme/app",
                "https://user@forge.example/acme/app",
                "git@forge.example:acme",
                "git@forge.example:../app.git",
                "https://forge.example/acme/app/extra",
                "https://other.example/acme/app",
                "https://forge.example.evil.example/acme/app",
                "git@other.example:acme/app.git",
                "ssh://git@other.example:2222/acme/app",
                ""
            })
    void anythingElseIsRefusedWithoutEchoingIt(String address) {
        assertThatThrownBy(() -> Names.repository(address, "https://forge.example/"))
                .isInstanceOfSatisfying(
                        DirectoryFailure.class,
                        failure -> {
                            assertThat(failure.kind()).isEqualTo(DirectoryFailure.Kind.FAILED);
                            assertThat(failure.getMessage())
                                    .doesNotContain(address.isEmpty() ? "\0" : address);
                        });
    }

    /** An instance whose web root is http lies on the loopback interface, as its adapter holds. */
    @Test
    void aRepositoryOfAnInstanceOverHttpIsNamedByItsHttpAddress() {
        final RepositoryAddress found =
                Names.repository(
                        "http://127.0.0.1:3000/git/acme/app.git", "http://127.0.0.1:3000/git/");

        assertThat(found.owner()).isEqualTo("acme");
        assertThat(found.name()).isEqualTo("app");
    }

    /** Harm: a repository of another server on this machine is asked for with this one's token. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "http://127.0.0.1:3001/acme/app",
                "http://127.0.0.1:30001/acme/app",
                "http://localhost:3000/acme/app",
                "http://127.0.0.1/acme/app",
                "https://127.0.0.1:3000/acme/app",
                "http://ann@127.0.0.1:3000/acme/app",
                "http://forge.example/acme/app"
            })
    void anAddressOfAnotherInstanceIsRefusedByOneOverHttp(String address) {
        assertThatThrownBy(() -> Names.repository(address, "http://127.0.0.1:3000/"))
                .isInstanceOf(DirectoryFailure.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "-a", "a/b", "a b", "a?x=1"})
    void aNameNoForgeTakesIsRefused(String name) {
        assertThatThrownBy(() -> Names.name(name, "login")).isInstanceOf(DirectoryFailure.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a..b", "my..repo", "a...b"})
    void twoDotsInsideANameAreAllowed(String name) {
        assertThat(Names.name(name, "login")).isEqualTo(name);
    }

    @ParameterizedTest
    @ValueSource(strings = {".", "..", ".hidden"})
    void aNameMadeOfDotsOrStartingWithOneIsRefused(String name) {
        assertThatThrownBy(() -> Names.name(name, "login")).isInstanceOf(DirectoryFailure.class);
    }

    @Test
    void githubComSshIsServedFromItsDocumentedSshHostOnAnyPort() {
        final String root = "https://github.com/";

        assertThat(Names.repository("ssh://git@ssh.github.com:443/acme/app.git", root).name())
                .isEqualTo("app");
        assertThat(Names.repository("git@ssh.github.com:acme/app.git", root).owner())
                .isEqualTo("acme");
        assertThatThrownBy(
                        () ->
                                Names.repository(
                                        "git@ssh.github.com:acme/app.git",
                                        "https://forge.example/"))
                .isInstanceOf(DirectoryFailure.class);
        assertThatThrownBy(() -> Names.repository("git@ssh.evil.example:acme/app.git", root))
                .isInstanceOf(DirectoryFailure.class);
    }

    @Test
    void aCommitIdIsFortyOrSixtyFourLowercaseHexDigits() {
        assertThat(Names.commit("a".repeat(40))).isTrue();
        assertThat(Names.commit("0".repeat(64))).isTrue();
        assertThat(Names.commit("A".repeat(40))).isFalse();
        assertThat(Names.commit("HEAD")).isFalse();
    }
}
