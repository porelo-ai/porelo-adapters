package org.fuin.porelo.build.http;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The forges page's adapter columns held to an adapter's describe. */
class ForgesPageTest {

    private static final AdapterDescription READS_STATUS =
            AdapterDescription.of(
                    "x",
                    List.of("https://<host>/"),
                    AdapterDescription.Service.of(
                            ForgeContracts.BUILD, List.of("token"), "read-status"));

    @TempDir Path dir;

    @Test
    void aPageThatSaysWhatTheAdapterServesPasses() throws Exception {
        final Path page = page("| `read-status` | P | served |\n| `read-log` | P | not served |\n");

        assertThatCode(
                        () ->
                                ForgesPage.check(
                                        page,
                                        "X adapter",
                                        READS_STATUS,
                                        List.of(ForgeContracts.BUILD)))
                .doesNotThrowAnyException();
    }

    @Test
    void aFunctionWithoutARowFails() throws Exception {
        // A function the contract names but the page leaves out would go unseen by a reader.
        final Path page = page("| `read-status` | P | served |\n");

        assertThatThrownBy(
                        () ->
                                ForgesPage.check(
                                        page,
                                        "X adapter",
                                        READS_STATUS,
                                        List.of(ForgeContracts.BUILD)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("read-log");
    }

    @Test
    void aRowClaimingAFunctionTheAdapterDoesNotServeFails() throws Exception {
        final Path page = page("| `read-status` | P | served |\n| `read-log` | P | served |\n");

        assertThatThrownBy(
                        () ->
                                ForgesPage.check(
                                        page,
                                        "X adapter",
                                        READS_STATUS,
                                        List.of(ForgeContracts.BUILD)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("read-log");
    }

    @Test
    void aRowOfAFunctionNoContractNamesFails() throws Exception {
        final Path page =
                page(
                        "| `read-status` | P | served |\n| `read-log` | P | not served |\n"
                                + "| `read-artifacts` | P | not served |\n");

        assertThatThrownBy(
                        () ->
                                ForgesPage.check(
                                        page,
                                        "X adapter",
                                        READS_STATUS,
                                        List.of(ForgeContracts.BUILD)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("read-artifacts");
    }

    @Test
    void aCellThatSaysNeitherIsRefused() throws Exception {
        final Path page = page("| `read-status` | P | partly |\n| `read-log` | P | not served |\n");

        assertThatThrownBy(() -> ForgesPage.served(page, "X adapter"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("partly");
    }

    @Test
    void aTableAfterAHeadingWithoutAnInterfaceBelongsToNoService() throws Exception {
        final Path page =
                page(
                        "| `read-status` | P | served |\n| `read-log` | P | not served |\n"
                                + "\n## Notes\n\n| Function | X offers | X adapter |\n|---|---|---|\n"
                                + "| `read-log` | P | served |\n");

        assertThatCode(
                        () ->
                                ForgesPage.check(
                                        page,
                                        "X adapter",
                                        READS_STATUS,
                                        List.of(ForgeContracts.BUILD)))
                .doesNotThrowAnyException();
    }

    @Test
    void aRowWithAnotherNumberOfCellsIsRefused() throws Exception {
        final Path page =
                page("| `read-status` | P | a | b | served |\n| `read-log` | P | not served |\n");

        assertThatThrownBy(() -> ForgesPage.served(page, "X adapter"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("read-status: the row has 5 cells, its table 3");
    }

    @Test
    void aDuplicateRowIsRefused() throws Exception {
        final Path page = page("| `read-status` | P | served |\n| `read-status` | P | served |\n");

        assertThatThrownBy(() -> ForgesPage.served(page, "X adapter"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("two rows read-status");
    }

    @Test
    void aTableWithoutTheAdaptersColumnIsRefused() throws Exception {
        final Path page = page("| `read-status` | P | served |\n");

        assertThatThrownBy(() -> ForgesPage.served(page, "Y adapter"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("has no column Y adapter");
    }

    @Test
    void aServiceThePageLacksFails() throws Exception {
        final Path page = page("| `read-status` | P | served |\n| `read-log` | P | not served |\n");

        assertThatThrownBy(
                        () ->
                                ForgesPage.check(
                                        page,
                                        "X adapter",
                                        READS_STATUS,
                                        List.of(ForgeContracts.BUILD, ForgeContracts.ADMIN)))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(ForgeContracts.ADMIN.varlinkInterface());
    }

    private Path page(final String rows) throws Exception {
        final Path page = dir.resolve("forges.md");
        Files.writeString(
                page,
                "# Forges\n\n## Build (`"
                        + ForgeContracts.BUILD.varlinkInterface()
                        + "`)\n\n| Function | X offers | X adapter |\n|---|---|---|\n"
                        + rows,
                StandardCharsets.UTF_8);
        return page;
    }
}
