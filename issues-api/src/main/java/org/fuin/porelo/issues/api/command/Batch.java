package org.fuin.porelo.issues.api.command;

import java.util.HashSet;
import java.util.List;
import org.fuin.porelo.issues.api.model.BatchId;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.LocalId;

/**
 * The commands of one change, with what the change was judged on.
 *
 * <ol>
 *   <li><b>Checked whole.</b> Before the first write the implementation reads what it needs and
 *       compares every expectation. If one fails, or a command cannot be carried out at all,
 *       nothing of the batch is written.
 *   <li><b>Written in order, as far as it goes.</b> The effect is that of the commands in their
 *       order. Once the implementation learns that a command failed it sends nothing more of the
 *       batch; what went in the same request stands with its own result.
 *   <li><b>Answered as it stands.</b> The result names what became of every command and carries the
 *       issues touched as the tracker holds them afterwards.
 * </ol>
 *
 * @param id the batch's own name
 * @param expectations what must still stand; empty to write over whatever stands
 * @param commands the commands, at least one, in the order their effect is wanted
 */
public record Batch(BatchId id, List<Expectation> expectations, List<Command> commands) {

    /**
     * Copies the lists; refuses an empty batch, a command id or a local id named twice, and a
     * command on a new issue that comes before its creation.
     */
    public Batch {
        expectations = List.copyOf(expectations);
        commands = List.copyOf(commands);
        if (commands.isEmpty()) {
            throw new IllegalArgumentException("A batch holds a command.");
        }
        final var ids = new HashSet<CommandId>();
        final var made = new HashSet<LocalId>();
        for (final Command command : commands) {
            if (!ids.add(command.id())) {
                throw new IllegalArgumentException("Command id named twice: " + command.id());
            }
            if (command instanceof Command.CreateIssue create) {
                if (!made.add(create.as())) {
                    throw new IllegalArgumentException("Local id named twice: " + create.as());
                }
            } else if (command instanceof Command.OnIssue on) {
                known(on.issue(), made);
            }
        }
    }

    /**
     * A batch that expects nothing.
     *
     * @param id the batch's own name
     * @param commands the commands
     */
    public Batch(final BatchId id, final List<Command> commands) {
        this(id, List.of(), commands);
    }

    private static void known(final IssueId issue, final HashSet<LocalId> made) {
        if (issue instanceof LocalId local && !made.contains(local)) {
            throw new IllegalArgumentException("Command on " + local + " before its creation.");
        }
    }
}
