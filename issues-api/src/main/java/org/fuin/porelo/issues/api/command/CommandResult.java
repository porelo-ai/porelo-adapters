package org.fuin.porelo.issues.api.command;

import org.fuin.porelo.issues.api.Failure;
import org.fuin.porelo.issues.api.model.CommandId;

/** What became of one command of a batch that was written. */
public sealed interface CommandResult {

    /**
     * Answers the command the result is of.
     *
     * @return its id
     */
    CommandId command();

    /**
     * Written.
     *
     * @param command the command
     */
    record Done(CommandId command) implements CommandResult {}

    /**
     * Nothing written, since the tracker stood so already.
     *
     * @param command the command
     */
    record Unchanged(CommandId command) implements CommandResult {}

    /**
     * Written in part: a command that took several steps at the tracker, of which one failed. The
     * batch's issues show what stands.
     *
     * @param command the command
     * @param why the failure of the step that failed
     */
    record Partly(CommandId command, Failure why) implements CommandResult {}

    /**
     * Not written, for certain.
     *
     * @param command the command
     * @param why the failure
     */
    record Failed(CommandId command, Failure why) implements CommandResult {}

    /**
     * Sent, and no answer came: it may stand or not. The batch's issues show it where they could be
     * read; a {@code CreateIssue} or an {@code AddComment} is never sent again unseen.
     *
     * @param command the command
     */
    record Unknown(CommandId command) implements CommandResult {}

    /**
     * Not sent, since a command before it failed or its outcome is unknown.
     *
     * @param command the command
     */
    record NotSent(CommandId command) implements CommandResult {}
}
