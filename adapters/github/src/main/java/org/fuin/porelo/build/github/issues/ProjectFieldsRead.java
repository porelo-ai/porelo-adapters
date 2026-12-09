package org.fuin.porelo.build.github.issues;

import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.forge.github.GitHubException;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.issues.api.ForgeIssuesRefused;
import org.jspecify.annotations.Nullable;

/**
 * A project's fields as GitHub holds them, read whole: what a board read names its fields by and
 * what a write sets a field or an option by.
 *
 * @param projectId The project's node id.
 * @param updatedAt When GitHub last changed the project: an item added, moved or removed, a value
 *     set, or an issue on it changed.
 * @param fields The fields by name; a later field of a name GitHub repeats stands for it.
 */
public record ProjectFieldsRead(String projectId, Instant updatedAt, Map<String, Field> fields) {

    /** The most pages of fields read, far above any project GitHub lets hold its fields. */
    static final int MOST_PAGES = 20;

    /**
     * One field.
     *
     * @param id Its node id.
     * @param databaseId Its number, as GitHub's REST calls name it.
     * @param dataType GitHub's data type: TEXT, NUMBER, SINGLE_SELECT, DATE, ITERATION and others.
     * @param options A single select's options, name to option id, in GitHub's order.
     */
    public record Field(String id, long databaseId, String dataType, Map<String, String> options) {

        /** Copies the options, keeping their order. */
        public Field {
            options = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(options));
        }
    }

    /** Copies the fields, keeping their order. */
    public ProjectFieldsRead {
        fields = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(fields));
    }

    /**
     * Returns a field by its name, or null when the project has none of that name.
     *
     * @param name The field's name.
     * @return The field.
     */
    public @Nullable Field field(final String name) {
        return fields.get(name);
    }

    /**
     * Reads every page of a project's fields.
     *
     * @param call The call.
     * @param project The project.
     * @param pace The pace every request goes through.
     * @return The fields.
     * @throws ForgeIssuesRefused NoSuchScope for a project GitHub does not show, or the error a
     *     failure of GitHub's names.
     */
    public static ProjectFieldsRead read(
            final IssueCall call, final References.Project project, final Pace pace) {
        if (project.user()) {
            // The forge client asks for an organization's project only.
            throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.NO_SUCH_SCOPE);
        }
        final Map<String, Field> fields = new LinkedHashMap<>();
        final Set<String> cursors = new HashSet<>();
        String projectId = "";
        Instant updatedAt = Instant.EPOCH;
        @Nullable String after = null;
        for (int page = 0; page < MOST_PAGES; page++) {
            final @Nullable String cursor = after;
            final GitHubGraphQl.ProjectFields answer;
            try {
                answer =
                        pace.read(
                                call,
                                () ->
                                        call.projects()
                                                .projectFields(
                                                        call.token(),
                                                        project.owner(),
                                                        project.number(),
                                                        cursor));
            } catch (final GitHubException e) {
                throw IssueFailures.of(e, ForgeIssuesRefused.Reason.NO_SUCH_SCOPE, false);
            }
            projectId = answer.id();
            if (page == 0) {
                updatedAt = answer.updatedAt();
            }
            if (projectId.isBlank()) {
                // No write could name the project, so the answer is not one GitHub sends.
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
            for (final GitHubGraphQl.ProjectField field : answer.fields()) {
                final Map<String, String> options = new LinkedHashMap<>();
                field.options().forEach(option -> options.put(option.name(), option.id()));
                fields.remove(field.name());
                fields.put(
                        field.name(),
                        new Field(field.id(), field.databaseId(), field.dataType(), options));
            }
            if (!Boolean.TRUE.equals(answer.pageInfo().hasNextPage())) {
                return new ProjectFieldsRead(projectId, updatedAt, fields);
            }
            after = answer.pageInfo().endCursor();
            if (after == null || after.isBlank()) {
                // A further page without a cursor cannot be read, and the fields read so far would
                // refuse a field on it as missing.
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
            if (!cursors.add(after)) {
                // A cursor GitHub answered before would read the same pages forever.
                throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
            }
        }
        throw new ForgeIssuesRefused(ForgeIssuesRefused.Reason.UNREACHABLE);
    }
}
