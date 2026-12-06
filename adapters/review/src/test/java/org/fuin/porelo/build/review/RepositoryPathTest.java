package org.fuin.porelo.build.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A path inside a repository and its one URI, for any forge. */
class RepositoryPathTest {

    @ParameterizedTest
    @ValueSource(strings = {"doc/a b.md", "src/Ä-ö.java", "a/b-c_d.e~f", "x+y=z (1).txt"})
    void aPathRoundTripsThroughItsUri(String path) {
        final String uri = RepositoryPath.uri(path);

        assertThat(uri)
                .as("only unreserved characters and slashes stay as they are")
                .matches("[A-Za-z0-9._~/%-]+");
        assertThat(RepositoryPath.path(uri))
                .as("decoding once gives the path back")
                .isEqualTo(path);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "/etc/passwd",
                "a/../b",
                "a/./b",
                "a//b",
                "./a",
                "a/",
                "a\\b",
                "C:x",
                "a\u202eb",
                "a%b"
            })
    void aPathTheProfileRefusesIsRefused(String path) {
        assertThatThrownBy(() -> RepositoryPath.uri(path))
                .as(
                        "no absolute, empty, dot or escaped component, backslash, drive prefix or refused character")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "a%2Fb",
                "a%5Cb",
                "a%25b",
                "a%2",
                "a b",
                "a%2fb",
                "doc/a%20b.md?x",
                "a%2e%2e/b",
                "%2e%2e/b"
            })
    void aUriThatIsNotThePathsOneEncodingIsRefused(String uri) {
        assertThatThrownBy(() -> RepositoryPath.path(uri))
                .as("no encoded separator or percent, no dot segment, no other spelling of a path")
                .isInstanceOf(IllegalArgumentException.class);
    }
}
