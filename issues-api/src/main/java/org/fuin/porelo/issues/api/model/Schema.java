package org.fuin.porelo.issues.api.model;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * What a board is made of, read once when a board is opened: everything a caller must know to write
 * commands the tracker can take.
 *
 * @param columns the board's columns in its order, by name
 * @param fields the board's fields, the column not among them
 * @param types the issue types new issues may have; empty without {@link Capability#ISSUE_TYPES}
 * @param scopes where the board's issues are kept and new ones may be made
 * @param capabilities what the tracker offers of what a tracker may lack
 * @param limits the most the tracker takes
 * @param defaultLabels the names of the labels the forge gives a new repository, empty where it
 *     gives none; {@code null} where the adapter does not say
 * @param priority the field that holds the priority; {@code null} where the board has none, and the
 *     tracker then keeps no priority
 */
public record Schema(
        List<String> columns,
        List<Field> fields,
        List<String> types,
        List<ScopeRef> scopes,
        Set<Capability> capabilities,
        Limits limits,
        @Nullable List<String> defaultLabels,
        @Nullable Priority priority) {

    /**
     * The most a tracker takes: characters of each text, and how many of the rest. Where one is
     * {@code null} the adapter names no limit, and the tracker's own refusal counts.
     *
     * @param title an issue's title
     * @param body an issue's text
     * @param comment a comment
     * @param children the issues below one parent
     * @param blockers the blockers of one issue
     * @param labels the labels of one issue
     * @param labelName the characters of a label's name
     * @param attachment what an issue's attachments may be; {@code null} where the board takes none
     */
    public record Limits(
            int title,
            int body,
            int comment,
            @Nullable Integer children,
            @Nullable Integer blockers,
            @Nullable Integer labels,
            @Nullable Integer labelName,
            @Nullable Attachment attachment) {}

    /**
     * What may be attached to an issue and fetched of it.
     *
     * @param attach the media types taken, each with the most bytes of a file of it
     * @param image the most bytes fetched of an image
     * @param file the most bytes fetched of any other file
     * @param images the media types counted as images
     * @param addresses the beginnings of the https addresses the tracker serves attachments under
     * @param removalNote what a person must know before a link to an attachment is removed; {@code
     *     null} where there is nothing to say
     */
    public record Attachment(
            Map<String, Long> attach,
            long image,
            long file,
            List<String> images,
            List<String> addresses,
            @Nullable String removalNote) {

        /** Copies the collections. */
        public Attachment {
            attach = Map.copyOf(attach);
            images = List.copyOf(images);
            addresses = List.copyOf(addresses);
        }
    }

    /** Copies the lists. */
    public Schema {
        columns = List.copyOf(columns);
        fields = List.copyOf(fields);
        types = List.copyOf(types);
        scopes = List.copyOf(scopes);
        capabilities = Set.copyOf(capabilities);
        defaultLabels = defaultLabels == null ? null : List.copyOf(defaultLabels);
    }

    /**
     * Answers whether the tracker offers a capability.
     *
     * @param capability the capability
     * @return whether it does
     */
    public boolean offers(final Capability capability) {
        return capabilities.contains(capability);
    }
}
