package org.fuin.porelo.build.http;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * The documentation page that sets what each forge offers beside what each adapter serves: its
 * adapter columns are held to an adapter's describe, so the page never claims more or less than the
 * adapter serves.
 */
public final class ForgesPage {

    /** The page, seen from an adapter module's directory, where its tests run. */
    public static final Path PAGE = Path.of("..", "..", "doc", "forges.md");

    private static final Pattern HEADING = Pattern.compile("^## .*\\(`([^`]+)`\\)\\s*$");
    private static final Pattern ROW = Pattern.compile("^\\| `([^`]+)` \\|.*");

    private ForgesPage() {
        throw new UnsupportedOperationException("Utility");
    }

    /**
     * Reads one adapter column: per contract, each function's row and whether the cell says it is
     * served.
     *
     * @param page The page to read.
     * @param column The column's heading, such as {@code GitHub adapter}.
     * @return Per contract, as its heading names it, each function in page order and whether it is
     *     served.
     * @throws IOException When the page cannot be read.
     */
    public static Map<String, Map<String, Boolean>> served(final Path page, final String column)
            throws IOException {
        final Map<String, Map<String, Boolean>> served = new LinkedHashMap<>();
        @Nullable String service = null;
        int index = -1;
        int width = -1;
        for (final String line : Files.readAllLines(page, StandardCharsets.UTF_8)) {
            if (line.startsWith("## ")) {
                // A heading that names no contract ends the service's table.
                final Matcher heading = HEADING.matcher(line);
                service = heading.matches() ? heading.group(1) : null;
                index = -1;
                continue;
            }
            if (service == null || !line.startsWith("|")) {
                continue;
            }
            final List<String> cells = cells(line);
            if (index < 0) {
                index = cells.indexOf(column);
                width = cells.size();
                if (index < 0) {
                    throw new IllegalStateException(
                            "The table of " + service + " has no column " + column);
                }
                continue;
            }
            final Matcher row = ROW.matcher(line);
            if (!row.matches()) {
                continue;
            }
            if (cells.size() != width) {
                throw new IllegalStateException(
                        service
                                + " "
                                + row.group(1)
                                + ": the row has "
                                + cells.size()
                                + " cells, its table "
                                + width);
            }
            final String cell = cells.get(index);
            final boolean yes =
                    switch (cell) {
                        case "served" -> true;
                        case "not served" -> false;
                        default ->
                                throw new IllegalStateException(
                                        service
                                                + " "
                                                + row.group(1)
                                                + ": the cell says neither served nor not"
                                                + " served: "
                                                + cell);
                    };
            final Map<String, Boolean> functions =
                    served.computeIfAbsent(service, any -> new LinkedHashMap<>());
            if (functions.put(row.group(1), yes) != null) {
                throw new IllegalStateException(service + " has two rows " + row.group(1));
            }
        }
        return served;
    }

    /**
     * Holds an adapter column of the page to an adapter's describe: every function of every service
     * contract has exactly one row, and its cell says served exactly when the describe names it.
     *
     * @param page The page to read.
     * @param column The adapter's column heading.
     * @param declared The adapter's describe.
     * @param contracts Every service contract the page has a table for.
     * @throws IOException When the page cannot be read.
     */
    public static void check(
            final Path page,
            final String column,
            final AdapterDescription declared,
            final List<Contract> contracts)
            throws IOException {
        final Map<String, Map<String, Boolean>> served = served(page, column);
        assertThat(served.keySet())
                .as("the page's services")
                .containsExactlyInAnyOrderElementsOf(
                        contracts.stream().map(ForgesPage::named).toList());
        for (final Contract contract : contracts) {
            final Map<String, Boolean> rows = served.get(named(contract));
            final Map<String, Boolean> wanted = new LinkedHashMap<>();
            for (final Function function : contract.functions()) {
                wanted.put(function.name(), declared.serves(contract.service(), function.name()));
            }
            assertThat(rows)
                    .as(
                            "%s of %s: each function's row and whether it is served",
                            column, named(contract))
                    .containsExactlyInAnyOrderEntriesOf(wanted);
        }
    }

    /**
     * Returns how the page's heading names a contract.
     *
     * @param contract The contract.
     * @return Its name and number, such as {@code Build 4.0}.
     */
    static String named(final Contract contract) {
        return contract.contract() + " " + contract.major() + "." + contract.minor();
    }

    private static List<String> cells(final String line) {
        final String inner = line.strip();
        return List.of(inner.substring(1, inner.length() - 1).split("\\|", -1)).stream()
                .map(String::strip)
                .toList();
    }
}
