package org.fuin.porelo.build.forgejo;

import static org.fuin.porelo.build.forgejo.FakeForgejo.make;
import static org.fuin.porelo.build.forgejo.FakeForgejo.user;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.build.contract.FakedCase;
import org.fuin.porelo.forge.forgejo.FailureKind;
import org.fuin.porelo.forge.forgejo.ForgejoException;
import org.fuin.porelo.forge.forgejo.model.PullReview;
import org.fuin.porelo.forge.forgejo.model.PullReviewComment;
import org.fuin.porelo.forge.forgejo.model.ServerVersion;

/**
 * What Forgejo holds for the published cases of reading a pull request's threads and opening one:
 * the suite's two threads, each comment in a submitted review, and what each case changes.
 */
final class ForgejoConversation {

    private static final OffsetDateTime WRITTEN = OffsetDateTime.parse("2026-10-30T09:14:02Z");

    /** More submitted reviews than one call reads. */
    private static final int TOO_MANY = 600;

    private static final long POSTED = 9;

    private ForgejoConversation() {}

    /**
     * Sets up the fake of one of these cases.
     *
     * @param name The case's name.
     * @param forge The fake.
     */
    static void apply(final String name, final FakeForgejo forge) {
        if (name.startsWith("comments-")) {
            conversation(name, forge);
        } else if (name.equals("post-lost-answer")) {
            forge.only(ForgejoScenes.REPOSITORY)
                    .createdReview(new FakeForgejo.Failure(FailureKind.WRITE_OUTCOME_UNKNOWN));
        } else if (name.startsWith("post-")) {
            forge.only(ForgejoScenes.REPOSITORY)
                    .version(make(ServerVersion.class, "version", "17.0.0+gitea-1.22.0"))
                    .createdReview(review(POSTED, "COMMENT"))
                    .reviewComments(
                            POSTED, List.of(comment(4467633645L, "doc/a b.md", 10, 0, false, "")));
        } else if (name.equals("token-refused")) {
            forge.pull(11, new FakeForgejo.Failure(FailureKind.CREDENTIAL_REFUSED));
        } else if (name.equals("token-error")) {
            // The client's words may carry what was sent; the answer never does.
            forge.pull(
                    11,
                    ForgejoException.refused(
                            422, "Forgejo refused the request sent with " + FakedCase.token()));
        }
    }

    private static void conversation(final String name, final FakeForgejo forge) {
        final String gate = "src/main/java/Gate.java";
        final String doc = "doc/a b.md";
        final String agreed =
                switch (name) {
                    case "comments-held-bidi" -> "Agreed\u202e.";
                    case "comments-held-zero-width" -> "Agreed\u200b.";
                    default -> "Agreed.";
                };
        final List<PullReviewComment> first =
                new ArrayList<>(
                        List.of(
                                comment(101, gate, 12, 0, false, "Use the constant [here]{0}."),
                                comment(201, doc, 0, 4, true, "Old line read wrong."),
                                comment(203, doc, 0, 4, false, "And again.")));
        final boolean span = name.equals("comments-span");
        if (span) {
            first.set(0, onLines(first.getFirst(), 10, 2));
        }
        if (name.equals("comments-outside-profile")) {
            first.add(comment(301, "README.md", 0, 0, false, "On the file."));
        }
        final PullReviewComment done = comment(102, gate, 12, 0, false, "Done \\ thanks.");
        final List<PullReview> reviews =
                new ArrayList<>(List.of(review(1, "COMMENT"), review(2, "COMMENT")));
        forge.only(ForgejoScenes.REPOSITORY)
                .pull(11, ForgejoServiceScenes.originPull())
                .user(user(3, "fixture-reviewer"))
                .reviewComments(1, first)
                .reviewComments(
                        2,
                        List.of(
                                span ? onLines(done, 10, 2) : done,
                                comment(202, doc, 0, 4, false, agreed)));
        if (name.equals("comments-pending")) {
            reviews.add(review(3, "PENDING"));
            forge.reviewComments(3, List.of(comment(901, gate, 12, 0, false, "Not sent yet.")));
        }
        if (name.equals("comments-cut-off")) {
            for (long id = 10; id < TOO_MANY; id++) {
                reviews.add(review(id, "COMMENT"));
                forge.reviewComments(id, List.of());
            }
        }
        forge.reviews(reviews);
    }

    /** A review of the pull request's head by its reviewer. */
    static PullReview review(final long id, final String state) {
        return make(
                PullReview.class,
                "id",
                id,
                "state",
                state,
                "user",
                user(3, "fixture-reviewer"),
                "commitId",
                ForgejoServiceScenes.HEAD);
    }

    /** The comment on the new side's lines from a first one on. */
    private static PullReviewComment onLines(
            final PullReviewComment comment, final int first, final long extra) {
        return make(
                PullReviewComment.class,
                "id",
                comment.id(),
                "path",
                comment.path(),
                "position",
                first,
                "extraLinesCount",
                extra,
                "body",
                comment.body(),
                "user",
                comment.user(),
                "createdAt",
                comment.createdAt());
    }

    private static PullReviewComment comment(
            final long id,
            final String path,
            final int onNew,
            final int onOld,
            final boolean resolved,
            final String body) {
        final boolean answer = id % 100 == 2;
        return make(
                PullReviewComment.class,
                "id",
                id,
                "path",
                path,
                "position",
                onNew,
                "originalPosition",
                onOld,
                "body",
                body,
                "user",
                answer ? user(771002, "example-author") : user(583231, "example-reviewer"),
                "resolver",
                resolved ? user(583231, "example-reviewer") : null,
                "createdAt",
                WRITTEN);
    }
}
