package org.fuin.porelo.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;
import org.fuin.porelo.agent.api.ProviderDefinitionReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Every definition the package installs is one porelo's own reader takes, and none is missing. */
class ProviderDefinitionsTest {

    /** Where the definitions lie, relative to the module, which is a test's working directory. */
    private static final Path DEFINITIONS = Path.of("definitions");

    /** The definitions the package installs; one added or removed changes this list. */
    private static final List<String> NAMES =
            List.of(
                    "anthropic.yaml",
                    "chatgpt.yaml",
                    "github-copilot.yaml",
                    "google-sign-in.yaml",
                    "google.yaml",
                    "openai.yaml",
                    "openrouter.yaml");

    static List<Path> definitions() throws IOException {
        try (Stream<Path> paths = Files.list(DEFINITIONS)) {
            return paths.sorted().toList();
        }
    }

    @Test
    void theModuleHoldsExactlyTheDefinitionsThePackageInstalls() throws IOException {
        assertThat(definitions())
                .extracting(path -> path.getFileName().toString())
                .containsExactlyElementsOf(NAMES);
    }

    @ParameterizedTest
    @MethodSource("definitions")
    void porelosReaderTakesEachDefinition(final Path definition) {
        assertThat(ProviderDefinitionReader.fromFile(definition)).isNotNull();
    }

    @Test
    void porelosReaderRefusesADefinitionItCannotRead() throws URISyntaxException {
        final Path broken =
                Path.of(
                        Objects.requireNonNull(
                                        ProviderDefinitionsTest.class.getResource(
                                                "broken-definition.yaml"))
                                .toURI());

        assertThatThrownBy(() -> ProviderDefinitionReader.fromFile(broken))
                .isInstanceOf(RuntimeException.class);
    }
}
