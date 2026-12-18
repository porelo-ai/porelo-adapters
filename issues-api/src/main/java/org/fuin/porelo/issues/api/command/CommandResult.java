package org.fuin.porelo.issues.api.command;

import java.util.List;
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
     * Sent, and whether it stands is not known. Looked up to the end, it is never sent again by the
     * caller; otherwise the caller settles it by reading the tracker first.
     *
     * @param command the command
     * @param why why it is not known, in the tracker's words where there are any
     * @param lookedUp whether the tracker was asked to the end what became of it
     * @param matches the references of the issues or comments it may have made, when several match;
     *     else empty
     */
    record Unknown(CommandId command, Failure why, boolean lookedUp, List<String> matches)
            implements CommandResult {

        /** Copies the matches. */
        public Unknown {
            matches = List.copyOf(matches);
        }

        /**
         * One whose lookup did not end, or that nobody looked up.
         *
         * @param command the command
         * @param why why it is not known
         */
        public Unknown(final CommandId command, final Failure why) {
            this(command, why, false, List.of());
        }
    }

    /**
     * Not sent, since a command before it failed or its outcome is unknown.
     *
     * @param command the command
     */
    record NotSent(CommandId command) implements CommandResult {}
}
