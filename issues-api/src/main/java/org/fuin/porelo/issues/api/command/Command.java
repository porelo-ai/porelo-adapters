package org.fuin.porelo.issues.api.command;

import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.CommandId;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.Label;
import org.fuin.porelo.issues.api.model.LabelEdit;
import org.fuin.porelo.issues.api.model.LocalId;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.jspecify.annotations.Nullable;

/**
 * One thing a caller wants changed, said as what shall stand afterwards and never as a request to
 * the tracker.
 *
 * <ul>
 *   <li>An {@link Edit} sets one {@link Part} of one issue. It says the state wanted, so sending it
 *       twice changes nothing the second time, and an issue that stands so already is answered
 *       unchanged with nothing written.
 *   <li>{@link CreateIssue} and {@link AddComment} add something. They are the two commands that
 *       must not be sent again unseen after an unknown outcome.
 *   <li>The label commands change a scope's list of labels, not an issue.
 * </ul>
 *
 * <p>An implementation writes the commands of one issue in as few requests as its tracker takes,
 * and a new issue's edits with its creation where the tracker allows.
 */
public sealed interface Command {

    /**
     * Answers the command's own name, unique within its batch.
     *
     * @return the id
     */
    CommandId id();

    /** A command on one issue. */
    sealed interface OnIssue extends Command {

        /**
         * Answers the issue the command is on.
         *
         * @return an issue that stands, or one the same batch creates before this command
         */
        IssueId issue();
    }

    /** A command that sets one part of one issue. */
    sealed interface Edit extends OnIssue {

        /**
         * Answers the part the command writes, which an expectation names to guard it.
         *
         * @return the part
         */
        Part part();
    }

    // ---------------------------------------------------------------- an issue's own parts

    /**
     * A new issue, off the board and with nothing but its texts: the commands after it in the same
     * batch give it everything else, naming it by {@code as}.
     *
     * @param id the command's id
     * @param as the name the batch's later commands call it by
     * @param scope where it is made
     * @param title its title
     * @param body its text
     * @param type its issue type, or null for the tracker's default
     */
    record CreateIssue(
            CommandId id,
            LocalId as,
            ScopeRef scope,
            String title,
            String body,
            @Nullable String type)
            implements OnIssue {

        @Override
        public IssueId issue() {
            return as;
        }
    }

    /**
     * An issue's title.
     *
     * @param id the command's id
     * @param issue the issue
     * @param title the title
     */
    record SetTitle(CommandId id, IssueId issue, String title) implements Edit {

        @Override
        public Part part() {
            return Part.Own.TITLE;
        }
    }

    /**
     * An issue's text, whole.
     *
     * @param id the command's id
     * @param issue the issue
     * @param body the text
     */
    record SetBody(CommandId id, IssueId issue, String body) implements Edit {

        @Override
        public Part part() {
            return Part.Own.BODY;
        }
    }

    /**
     * An issue's type.
     *
     * @param id the command's id
     * @param issue the issue
     * @param type the type, one of the schema's
     */
    record SetType(CommandId id, IssueId issue, String type) implements Edit {

        @Override
        public Part part() {
            return Part.Own.TYPE;
        }
    }

    /**
     * An issue closed. Where a tracker closes an issue by its column, a {@link MoveTo} of the same
     * batch says which.
     *
     * @param id the command's id
     * @param issue the issue
     * @param reason why; a tracker that keeps no reasons closes it all the same
     */
    record Close(CommandId id, IssueId issue, CloseReason reason) implements Edit {

        @Override
        public Part part() {
            return Part.Own.OPEN;
        }
    }

    /**
     * An issue open again.
     *
     * @param id the command's id
     * @param issue the issue
     */
    record Reopen(CommandId id, IssueId issue) implements Edit {

        @Override
        public Part part() {
            return Part.Own.OPEN;
        }
    }

    /**
     * The accounts an issue is assigned to.
     *
     * @param id the command's id
     * @param issue the issue
     * @param assignees the accounts, by their names at the tracker
     */
    record SetAssignees(CommandId id, IssueId issue, Members<String> assignees) implements Edit {

        @Override
        public Part part() {
            return Part.Own.ASSIGNEES;
        }
    }

    /**
     * An issue's labels. A label the scope's list does not hold yet is made.
     *
     * @param id the command's id
     * @param issue the issue
     * @param labels the labels, by name
     */
    record SetLabels(CommandId id, IssueId issue, Members<String> labels) implements Edit {

        @Override
        public Part part() {
            return Part.Own.LABELS;
        }
    }

    // ---------------------------------------------------------------- an issue's links

    /**
     * The issue an issue is a part of.
     *
     * @param id the command's id
     * @param issue the issue
     * @param parent the parent, or null for none
     */
    record SetParent(CommandId id, IssueId issue, @Nullable IssueId parent) implements Edit {

        @Override
        public Part part() {
            return Part.Own.PARENT;
        }
    }

    /**
     * An issue's own parts, the other end of {@link SetParent}: used to set many at once, or their
     * order.
     *
     * @param id the command's id
     * @param issue the parent
     * @param children its parts
     */
    record SetChildren(CommandId id, IssueId issue, Members<IssueId> children) implements Edit {

        @Override
        public Part part() {
            return Part.Own.CHILDREN;
        }
    }

    /**
     * The issues an issue waits on.
     *
     * @param id the command's id
     * @param issue the issue that waits
     * @param blockedBy the issues it waits on
     */
    record SetBlockers(CommandId id, IssueId issue, Members<IssueId> blockedBy) implements Edit {

        @Override
        public Part part() {
            return Part.Own.BLOCKED_BY;
        }
    }

    // ---------------------------------------------------------------- an issue on the board

    /**
     * An issue made an item of the board. A {@link MoveTo}, {@link SetField} or {@link Rank} of an
     * issue that is off the board puts it there by itself; this command is for an issue that gets
     * nothing else.
     *
     * @param id the command's id
     * @param issue the issue
     */
    record PutOnBoard(CommandId id, IssueId issue) implements Edit {

        @Override
        public Part part() {
            return Part.Own.ON_BOARD;
        }
    }

    /**
     * An issue's column. Whether the tracker keeps the column as a field or as a step of a workflow
     * is the implementation's matter, as is the way from the issue's column to this one.
     *
     * @param id the command's id
     * @param issue the issue
     * @param column the column, by its name in the schema
     */
    record MoveTo(CommandId id, IssueId issue, String column) implements Edit {

        @Override
        public Part part() {
            return Part.Own.COLUMN;
        }
    }

    /**
     * An issue's place in the board's order.
     *
     * @param id the command's id
     * @param issue the issue
     * @param position the place
     */
    record Rank(CommandId id, IssueId issue, Position position) implements Edit {

        @Override
        public Part part() {
            return Part.Own.RANK;
        }
    }

    /**
     * One board field of an issue.
     *
     * @param id the command's id
     * @param issue the issue
     * @param field the field, by its name in the schema
     * @param value the value, of the field's kind, or null to clear it
     */
    record SetField(CommandId id, IssueId issue, FieldName field, @Nullable FieldValue value)
            implements Edit {

        @Override
        public Part part() {
            return new Part.BoardField(field);
        }
    }

    // ---------------------------------------------------------------- comments

    /**
     * A comment added to an issue.
     *
     * @param id the command's id
     * @param issue the issue
     * @param text the comment
     */
    record AddComment(CommandId id, IssueId issue, String text) implements OnIssue {}

    // ---------------------------------------------------------------- a scope's label list

    /**
     * A label added to a scope's list; one of that name standing as given is answered unchanged.
     *
     * @param id the command's id
     * @param scope the scope
     * @param label the label
     */
    record CreateLabel(CommandId id, ScopeRef scope, Label label) implements Command {}

    /**
     * A label of a scope's list renamed, recolored or described anew, on every issue that has it.
     *
     * @param id the command's id
     * @param scope the scope
     * @param name the label's name now
     * @param edit what is set
     */
    record UpdateLabel(CommandId id, ScopeRef scope, String name, LabelEdit edit)
            implements Command {}

    /**
     * A label taken from a scope's list and from every issue that has it.
     *
     * @param id the command's id
     * @param scope the scope
     * @param name the label's name
     */
    record DeleteLabel(CommandId id, ScopeRef scope, String name) implements Command {}
}
