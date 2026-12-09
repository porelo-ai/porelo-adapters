package org.fuin.porelo.issues.api.model;

import java.net.URI;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * A comment on an issue.
 *
 * @param ref its reference
 * @param url its address for a person, or null where the tracker gives none
 * @param author who wrote it, or null where the tracker does not say
 * @param written when it was written
 * @param text its text
 */
public record Comment(
        CommentRef ref, @Nullable URI url, @Nullable Author author, Instant written, String text) {}
