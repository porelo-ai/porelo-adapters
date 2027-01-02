package org.fuin.porelo.build.review;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Cuts a pull request's results into the profile's pages: at most {@link #RESULT_LIMIT} results and
 * {@link #BYTE_LIMIT} bytes of UTF-8 per document, and at least one result while any are left.
 *
 * <p>A page's cursor is the index of its first result in the whole conversation, read anew each
 * call, and a digest of the results before it, their guids and which are outdated. When the
 * conversation read anew no longer has those results before the index, a result was dropped, added,
 * moved or became outdated between two pages: that page and every later one of the same walk say
 * {@code partial}, so the walk never ends complete after skipping or repeating a result.
 */
public final class ReviewPage {

    /** At most this many results in one document. */
    public static final int RESULT_LIMIT = 100;

    /** At most this many bytes of UTF-8 in one document. */
    public static final int BYTE_LIMIT = 1_048_576;

    private static final Pattern CURSOR =
            Pattern.compile("(0|[1-9][0-9]{0,8})\\.([0-9a-f]{16})(\\.x)?");

    private static final String CHANGED = ".x";

    private static final ObjectMapper JSON = new ObjectMapper();

    private ReviewPage() {}

    /** Writes the document of a page, as {@link #document} does. */
    @FunctionalInterface
    public interface Writer {

        /**
         * Writes a page's document.
         *
         * @param run What the run says.
         * @param results The page's results.
         * @param completeness {@code complete} or {@code partial}.
         * @return The document.
         */
        ObjectNode write(Run run, List<ObjectNode> results, String completeness);
    }

    /**
     * One page and where the next begins.
     *
     * @param document The page's document.
     * @param text The document as written, at most {@link #BYTE_LIMIT} bytes.
     * @param cursor Where the next page begins, or {@code null} on the last.
     */
    public record Page(ObjectNode document, String text, @Nullable String cursor) {}

    /**
     * Writes the page that begins at a cursor.
     *
     * @param results Every result of the conversation, in its order.
     * @param complete Whether the conversation was read whole with nothing held.
     * @param at Where the page begins.
     * @param document Writes a document of the given results and completeness.
     * @return The page.
     */
    public static Page page(
            List<ObjectNode> results,
            boolean complete,
            Cursor at,
            BiFunction<List<ObjectNode>, String, ObjectNode> document) {
        final int from = at.index();
        // The conversation may have shrunk since the cursor was written: nothing more to read.
        if (from > results.size()) {
            return written(document.apply(List.of(), "partial"), null);
        }
        final boolean changed = at.changed() || !at.digest().equals(digest(results, from));
        final List<ObjectNode> taken = new ArrayList<>();
        for (int i = from; i < results.size() && taken.size() < RESULT_LIMIT; i++) {
            taken.add(results.get(i));
            // "complete" is the longer word, so a page that fits with it fits either way.
            if (bytes(written(document.apply(taken, "complete"), null).text()) > BYTE_LIMIT) {
                taken.remove(taken.size() - 1);
                if (taken.isEmpty()) {
                    throw new IllegalStateException("A single result does not fit a document");
                }
                break;
            }
        }
        final int next = from + taken.size();
        final boolean last = next == results.size();
        return written(
                document.apply(taken, last && complete && !changed ? "complete" : "partial"),
                last ? null : next + "." + digest(results, next) + (changed ? CHANGED : ""));
    }

    /**
     * What a pull request's page says of its run.
     *
     * @param repositoryUrl The forge's https URL of the repository.
     * @param pullRequestUrl The pull request's https URL.
     * @param head The reviewed head commit.
     * @param mergeBase The merge base, the old side of the diff.
     */
    public record Run(String repositoryUrl, String pullRequestUrl, String head, String mergeBase) {}

    /**
     * Writes a profile 2 page of a pull request's results.
     *
     * @param run What the run says.
     * @param results At most {@link #RESULT_LIMIT} results.
     * @param completeness {@code complete} or {@code partial}.
     * @return The document.
     */
    public static ObjectNode document(Run run, List<ObjectNode> results, String completeness) {
        final ObjectNode root = JSON.createObjectNode();
        root.put("version", "2.1.0");
        root.put("$schema", "https://json.schemastore.org/sarif-2.1.0.json");
        root.putObject("properties")
                .put("porelo/profileVersion", "2")
                .put("porelo/documentKind", "page");
        final ObjectNode out = root.putArray("runs").addObject();
        out.putObject("tool").putObject("driver").put("name", "Porelo");
        out.putArray("versionControlProvenance")
                .addObject()
                .put("repositoryUri", run.repositoryUrl())
                .put("revisionId", run.head());
        out.put("columnKind", "unicodeCodePoints");
        out.putObject("properties")
                .put("porelo/pullRequest", run.pullRequestUrl())
                .put("porelo/baseRevisionId", run.mergeBase())
                .put("porelo/completeness", completeness);
        final var array = out.putArray("results");
        results.forEach(array::add);
        return root;
    }

    /** A cursor no page of this class gave; checked, so that no other fault is taken for it. */
    public static final class BadCursor extends Exception {

        private static final long serialVersionUID = 1L;

        private BadCursor() {
            super("not a cursor this adapter wrote");
        }
    }

    /**
     * Where a page begins.
     *
     * @param index The index of its first result.
     * @param digest What came before it.
     * @param changed Whether its walk already saw a change.
     */
    public record Cursor(int index, String digest, boolean changed) {

        /**
         * Reads a page's cursor.
         *
         * @param cursor The cursor: {@code null} or empty for the first page.
         * @return Where the page begins.
         * @throws BadCursor If it is not one this class writes.
         */
        public static Cursor of(@Nullable String cursor) throws BadCursor {
            if (cursor == null || cursor.isEmpty()) {
                return new Cursor(0, ReviewPage.digest(List.of(), 0), false);
            }
            final var m = CURSOR.matcher(cursor);
            if (!m.matches()) {
                throw new BadCursor();
            }
            return new Cursor(Integer.parseInt(m.group(1)), m.group(2), m.group(3) != null);
        }
    }

    /**
     * The first 16 hex digits of SHA-256 over the guids of the first {@code count} results, each
     * outdated one marked.
     */
    private static String digest(List<ObjectNode> results, int count) {
        final MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is missing", ex);
        }
        for (int i = 0; i < count; i++) {
            sha.update(results.get(i).path("guid").asText().getBytes(StandardCharsets.UTF_8));
            if (results.get(i).path("properties").path(ProfileResult.OUTDATED).asBoolean()) {
                sha.update((byte) '!');
            }
            sha.update((byte) '\n');
        }
        return HexFormat.of().formatHex(sha.digest(), 0, 8);
    }

    private static Page written(ObjectNode document, @Nullable String cursor) {
        try {
            return new Page(document, JSON.writeValueAsString(document), cursor);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("A document could not be written", ex);
        }
    }

    private static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
