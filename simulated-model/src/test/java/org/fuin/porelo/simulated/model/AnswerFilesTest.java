package org.fuin.porelo.simulated.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Harm: a file with a mistake is taken in part, or the message about it shows the key it holds. */
class AnswerFilesTest {

    private static final String KEY = "invented-key";

    @TempDir private Path folder;

    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                "refused: invented-key",
                "refused: [{name: a, key: invented-key",
                "refused: [{name: a, invented-key: b}]",
                "refused: [{name: a, key: {b: invented-key}}]",
                "refused: [{name: a, key: invented-key, key: invented-key}]",
                "refused: [{name: a, key: invented-key, first: b}]",
                "refused: [{name: a, key: invented-key}, {name: a, key: b}]",
                "refused: [{name: a, key: invented-key}, {name: b, key: invented-key}]",
                "refused: [{key: invented-key}]",
                "refused: [{name: a, key: invented-key}]\n---\nrefused: []",
                "refused: [{name: a}]",
                "refused: [~]",
                "conversations: [{name: a, first: b}]",
                "conversations: [{name: a, answers: [{name: c, newest: d, text: e}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, text: e}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d, calls:"
                        + " [{tool: e}]}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d, text: e},"
                        + " {name: c, newest: d, text: e}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d,"
                        + " text: '{{v}}', values: [{name: v}]}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d,"
                        + " text: '{{v}}', values: [{find: '(x)'}]}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d,"
                        + " text: '{{v}}', values: [{name: v, find: '(invented-key'}]}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d,"
                        + " text: '{{v}}', values: [{name: v, find: 'x'}]}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d,"
                        + " text: '{{v}}', values: [{name: v, find: '(x)(y)'}]}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d,"
                        + " text: '{{v}}', values: [{name: w, find: '(x)'}]}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d,"
                        + " text: '{{v v}}', values: [{name: v v, find: '(x)'}]}]}]",
                "conversations: [{name: a, first: b, answers: [{name: c, newest: d,"
                        + " text: '{{v}}', values: [{name: v, find: '(x)'}, {name: v, find: '(y)'}]}]}]",
                "requests: [{name: a, method: POST, path: /v1/messages, text: b}]",
                "requests: [{name: a, method: POST, path: /v1/messages, holds: b, json: {}}]",
                "requests: [{name: a, method: GET, path: /b}]",
                "requests: [{name: a, method: GET, path: /b, text: c}]",
                "requests: [{name: a, method: HEAD, path: /b, json: {}}]"
            })
    void refusesAFileWithAMistakeWithoutShowingAKey(final String content) throws Exception {
        final Path file = folder.resolve("answers.yml");
        Files.writeString(file, content);

        final UnusableInput refused =
                catchThrowableOfType(UnusableInput.class, () -> AnswerFiles.read(List.of(file)));

        assertThat(refused).as("the refusal of: %s", content).isNotNull();
        assertThat(refused).as("the cause, which could quote the file").hasNoCause();
        assertThat(refused.getMessage())
                .as("the message names the file and no key")
                .contains("answers.yml")
                .doesNotContain(KEY);
    }
}
