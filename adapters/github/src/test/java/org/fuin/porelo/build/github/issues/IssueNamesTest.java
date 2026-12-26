package org.fuin.porelo.build.github.issues;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Harm guarded: a command that reaches another issue than the one a person named. */
class IssueNamesTest {

    private final IssueNames names = new IssueNames("Porelo-AI");

    @ParameterizedTest
    @CsvSource({
        "porelo-ai/porelo-project#502,porelo-project#502,porelo-project#0000000502,#502,"
                + "Porelo-AI/porelo-project#502",
        "Porelo-AI/Porelo-Host#9,porelo-host#9,porelo-host#0000000009,#9,Porelo-AI/porelo-host#9",
        "Other/Repo#12,other/repo#12,other/repo#0000000012,#12,other/repo#12",
        "porelo-ai/.github#3,porelo-ai/.github#3,porelo-ai/.github#0000000003,#3,"
                + "Porelo-AI/.github#3",
        "porelo-ai/a..b#3,porelo-ai/a..b#3,porelo-ai/a..b#0000000003,#3,Porelo-AI/a.%2Eb#3"
    })
    void shouldNameAnIssueAsPeopleOfTheBoardDo(
            final String full,
            final String reference,
            final String sortKey,
            final String shortName,
            final String mention) {
        assertThat(
                        List.of(
                                names.reference(full),
                                names.sortKey(full),
                                names.shortName(full),
                                names.mention(full)))
                .containsExactly(reference, sortKey, shortName, mention);
    }

    @Test
    void shouldSortByNumberWithinARepositoryAndKeepRepositoriesApart() {
        final List<String> wanted =
                Stream.of("porelo", "porelo-host")
                        .flatMap(
                                repository ->
                                        Stream.of(9, 99, 502, 1342)
                                                .map(n -> "porelo-ai/" + repository + "#" + n))
                        .toList();

        assertThat(
                        wanted.reversed().stream()
                                .sorted(java.util.Comparator.comparing(names::sortKey))
                                .toList())
                .isEqualTo(wanted);
    }

    @ParameterizedTest
    @CsvSource({
        "porelo-project#502,Porelo-AI/porelo-project#502",
        "other/repo#12,other/repo#12",
        "other/porelo-project#502,other/porelo-project#502",
        "porelo-ai/.github#3,porelo-ai/.github#3",
        "porelo-ai/_x#3,porelo-ai/_x#3",
        "porelo-ai/a..b#3,porelo-ai/a..b#3"
    })
    void shouldFindTheIssueAReferenceNames(final String reference, final String full) {
        assertThat(names.full(reference)).isEqualTo(full);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "porelo-ai/porelo-project#502",
                "Porelo-AI/porelo-project#502",
                "Porelo-Project#502",
                "Other/repo#12",
                "porelo-project#0502",
                "porelo-project",
                "#502",
                "/porelo-project#502",
                "a/b/c#1",
                "porelo-ai/.#1",
                "porelo-ai/..#1",
                "a#1/b#2",
                "porelo-project#99999999999",
                "NOMBA-123456"
            })
    void shouldFindNoIssueForAnotherForm(final String reference) {
        assertThat(names.full(reference)).isNull();
    }
}
