package org.fuin.porelo.issues.api.model;

import org.jspecify.annotations.Nullable;

/**
 * What a fetched attachment is; its bytes are in the file the caller named.
 *
 * @param name the name to show, cleaned so that it can be a file's; {@code null} where the tracker
 *     and the issue's text give none
 * @param contentType its media type as the tracker names it
 * @param size how many bytes were written
 */
public record FetchedAttachment(@Nullable String name, String contentType, long size) {}
