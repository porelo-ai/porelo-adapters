package org.fuin.porelo.issues.api.command;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.CommentRef;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Part;
import org.jspecify.annotations.Nullable;

/** What became of a batch. */
public sealed interface BatchResult {

    /**
     * Answers the batch the result is of.
     *
     * @return its id
     */
    BatchId batch();

    /**
     * The batch passed its check and was written as far as it went.
     *
     * @param batch the batch
     * @param commands what became of each command, in the batch's order
     * @param created the issue each {@code CreateIssue} made, by its local id; one whose creation
     *     failed or is unknown is left out
     * @param comments the comment each {@code AddComment} made, by its command's id
     * @param issues every issue the batch changed, the parent a moved child left included, as the
     *     tracker holds it afterwards; one that could not be read is left out, and the caller reads
     *     it by name, as the one further read a failure costs
     */
    record Written(
            BatchId batch,
            List<CommandResult> commands,
            Map<LocalId, IssueRef> created,
            Map<CommandId, CommentRef> comments,
            List<Issue> issues)
            implements BatchResult {

        /** Copies the collections. */
        public Written {
            commands = List.copyOf(commands);
            created = Map.copyOf(created);
            comments = Map.copyOf(comments);
            issues = List.copyOf(issues);
        }

        /**
         * Answers whether every command stands at the tracker, written or standing already.
         *
         * @return whether the batch is whole
         */
        public boolean whole() {
            return commands.stream()
                    .allMatch(
                            result ->
                                    result instanceof CommandResult.Done
                                            || result instanceof CommandResult.Unchanged);
        }
    }

    /**
     * An expectation failed: nothing was written.
     *
     * @param batch the batch
     * @param changed each issue that no longer stands as expected, with the parts that differ
     * @param issues those issues as the tracker holds them now
     */
    record Conflict(BatchId batch, Map<IssueRef, Set<Part>> changed, List<Issue> issues)
            implements BatchResult {

        /** Copies the collections. */
        public Conflict {
            changed = Map.copyOf(changed);
            issues = List.copyOf(issues);
        }
    }

    /**
     * The batch could not be begun: nothing was written.
     *
     * @param batch the batch
     * @param command the command at fault, or null when the failure is none of one command
     * @param why the failure
     */
    record NotWritten(BatchId batch, @Nullable CommandId command, Failure why)
            implements BatchResult {}
}
