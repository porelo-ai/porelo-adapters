package org.fuin.porelo.build.github;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.forge.github.GitHubGraphQl;
import org.fuin.porelo.forge.github.model.PullRequestReviewComment;
import org.fuin.porelo.forge.github.model.SimpleUser;
import org.jspecify.annotations.Nullable;

/**
 * A pull request's conversation as a fake answers it, in two forms of the same comments: the line
 * comments of the REST interface and the threads of the GraphQL one. A test changes a field of one
 * comment or thread and reads both forms anew.
 *
 * <p>It holds two threads: PRRT_1, open, on lines 10 to 12 of the new side, a root and one reply;
 * and PRRT_2, resolved, on line 4 of the old side, a root and two replies.
 */
public final class Conversations {

    /** The commit every comment here was written against. */
    public static final String WRITTEN_AT = "1c5a9f0e2b7d4c6a8e3f5b1d9c7a2e4f6b8d0a13";

    /** One line comment, as both interfaces name it. */
    public static final class Note {
        /** Its REST id. */
        public long id;

        /** The file. */
        public String path = "";

        /** The span's first line, or {@code null} for one line. */
        public @Nullable Integer startLine;

        /** The span's last line, or {@code null} when GitHub places it on none. */
        public @Nullable Integer line;

        /** The first line it was written on, or {@code null} for the one GitHub places it on. */
        public @Nullable Integer originalStartLine;

        /** The last line it was written on, or {@code null} for the one GitHub places it on. */
        public @Nullable Integer originalLine;

        /** The commit it was written against. */
        public @Nullable String originalCommit = WRITTEN_AT;

        /** {@code LEFT} or {@code RIGHT}. */
        public @Nullable String side;

        /** The span's first side, or {@code null}. */
        public @Nullable String startSide;

        /** The root it answers, or {@code null} for a root. */
        public @Nullable Long replyTo;

        /** Its Markdown. */
        public String body = "";

        /** Its author's login, or {@code null} for a deleted account. */
        public @Nullable String login;

        /** Its author's id. */
        public long user;

        /** When it was written. */
        public String createdAt = "2026-10-30T09:14:02Z";

        /** Whether it is on a file rather than a line. */
        public boolean file;

        /** Whether only its author sees it. */
        public boolean pending;

        /** Whether the REST interface lists it. */
        public boolean listed = true;

        PullRequestReviewComment rest() {
            final String name = login;
            return Models.of(
                    PullRequestReviewComment.class,
                    "id",
                    id,
                    "path",
                    path,
                    "startLine",
                    startLine,
                    "originalStartLine",
                    originalStartLine == null ? startLine : originalStartLine,
                    "line",
                    line,
                    "originalLine",
                    originalLine == null ? line : originalLine,
                    "originalCommitId",
                    originalCommit,
                    "side",
                    side == null ? null : PullRequestReviewComment.SideEnum.valueOf(side),
                    "startSide",
                    startSide == null
                            ? null
                            : PullRequestReviewComment.StartSideEnum.valueOf(startSide),
                    "inReplyToId",
                    replyTo,
                    "body",
                    body,
                    "user",
                    name == null ? null : Models.of(SimpleUser.class, "login", name, "id", user),
                    "createdAt",
                    OffsetDateTime.parse(createdAt),
                    "updatedAt",
                    OffsetDateTime.parse("2026-11-02T08:00:00Z"),
                    "subjectType",
                    file
                            ? PullRequestReviewComment.SubjectTypeEnum.FILE
                            : PullRequestReviewComment.SubjectTypeEnum.LINE);
        }

        GitHubGraphQl.Comment node() {
            return new GitHubGraphQl.Comment(
                    "PRRC_" + id,
                    id,
                    body,
                    OffsetDateTime.parse(createdAt),
                    null,
                    pending ? "PENDING" : "SUBMITTED");
        }
    }

    /** One thread, as the GraphQL interface names it. */
    public static final class Strand {
        /** Its node id. */
        public String id = "";

        /** Whether it is resolved. */
        public boolean resolved;

        /** Whether its lines are gone from the diff. */
        public boolean outdated;

        /** The file. */
        public String path = "";

        /** {@code LEFT} or {@code RIGHT}. */
        public String side = "RIGHT";

        /** Its comments, in order; the same note may stand twice. */
        public final List<Note> notes = new ArrayList<>();

        /** Whether its comments go on past those listed. */
        public boolean more;

        /** Whether the comments' REST ids are missing. */
        public boolean noIds;

        GitHubGraphQl.ReviewThread node() {
            final List<GitHubGraphQl.Comment> comments = new ArrayList<>();
            for (final Note note : notes) {
                final GitHubGraphQl.Comment comment = note.node();
                comments.add(
                        noIds
                                ? new GitHubGraphQl.Comment(
                                        comment.id(),
                                        null,
                                        comment.body(),
                                        comment.createdAt(),
                                        null,
                                        comment.state())
                                : comment);
            }
            return new GitHubGraphQl.ReviewThread(
                    id,
                    resolved,
                    outdated,
                    path,
                    null,
                    side,
                    null,
                    null,
                    new GitHubGraphQl.Comments(
                            comments, new GitHubGraphQl.PageInfo(more, more ? "Y3Vyc29y" : null)));
        }
    }

    /** Every line comment, in REST order. */
    public final List<Note> notes = new ArrayList<>();

    /** Every thread, in GraphQL order. */
    public final List<Strand> strands = new ArrayList<>();

    /** Returns the two threads described above. */
    public static Conversations sample() {
        final Conversations sample = new Conversations();
        final Note n101 = note(101, "src/main/java/Gate.java", 10, 12, "RIGHT", null);
        n101.startSide = "RIGHT";
        n101.body = "Use the constant [here]{0}.";
        reviewer(n101);
        final Note n102 = note(102, "src/main/java/Gate.java", 10, 12, "RIGHT", 101L);
        n102.startSide = "RIGHT";
        n102.body = "Done \\ thanks.";
        author(n102);
        final Note n201 = note(201, "doc/a b.md", null, 4, "LEFT", null);
        n201.body = "Old line read wrong.";
        reviewer(n201);
        final Note n202 = note(202, "doc/a b.md", null, 4, "LEFT", 201L);
        n202.body = "Agreed.";
        author(n202);
        final Note n203 = note(203, "doc/a b.md", null, 4, "LEFT", 201L);
        n203.body = "And again.";
        reviewer(n203);
        sample.notes.addAll(List.of(n101, n102, n201, n202, n203));
        sample.strands.add(strand("PRRT_1", false, "src/main/java/Gate.java", "RIGHT", n101, n102));
        sample.strands.add(strand("PRRT_2", true, "doc/a b.md", "LEFT", n201, n202, n203));
        return sample;
    }

    /**
     * Returns a note, by its REST id.
     *
     * @param id The id.
     * @return The note.
     */
    public Note note(final long id) {
        return notes.stream().filter(n -> n.id == id).findFirst().orElseThrow();
    }

    /**
     * Returns a thread, by its node id.
     *
     * @param id The id.
     * @return The thread.
     */
    public Strand strand(final String id) {
        return strands.stream().filter(s -> s.id.equals(id)).findFirst().orElseThrow();
    }

    /**
     * Makes a later push change a thread's lines: GitHub marks it outdated and places its comments
     * on no line, and they keep the lines they were written on.
     *
     * @param id The thread's node id.
     */
    public void outdate(final String id) {
        final Strand strand = strand(id);
        strand.outdated = true;
        for (final Note note : strand.notes) {
            note.originalStartLine = note.startLine;
            note.originalLine = note.line;
            note.startLine = null;
            note.line = null;
        }
    }

    /** Returns the line comments as the REST interface lists them. */
    public List<PullRequestReviewComment> rest() {
        return notes.stream().filter(n -> n.listed).map(Note::rest).toList();
    }

    /** Returns the threads as the GraphQL interface lists them. */
    public List<GitHubGraphQl.ReviewThread> threads() {
        return strands.stream().map(Strand::node).toList();
    }

    /**
     * Returns a note.
     *
     * @param id Its REST id.
     * @param path Its file.
     * @param start Its span's first line, or {@code null}.
     * @param line Its line.
     * @param side Its side.
     * @param replyTo The root it answers, or {@code null}.
     * @return The note, by the reviewer.
     */
    public static Note note(
            final long id,
            final String path,
            final @Nullable Integer start,
            final @Nullable Integer line,
            final String side,
            final @Nullable Long replyTo) {
        final Note note = new Note();
        note.id = id;
        note.path = path;
        note.startLine = start;
        note.line = line;
        note.side = side;
        note.replyTo = replyTo;
        reviewer(note);
        return note;
    }

    /**
     * Returns a thread.
     *
     * @param id Its node id.
     * @param resolved Whether it is resolved.
     * @param path Its file.
     * @param side Its side.
     * @param notes Its comments.
     * @return The thread.
     */
    public static Strand strand(
            final String id,
            final boolean resolved,
            final String path,
            final String side,
            final Note... notes) {
        final Strand strand = new Strand();
        strand.id = id;
        strand.resolved = resolved;
        strand.path = path;
        strand.side = side;
        strand.notes.addAll(List.of(notes));
        return strand;
    }

    private static void reviewer(final Note note) {
        note.login = "example-reviewer";
        note.user = 583231;
    }

    private static void author(final Note note) {
        note.login = "example-author";
        note.user = 771002;
    }
}
