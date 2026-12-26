package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.FieldName;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.model.ScopeRef;
import org.fuin.porelo.issues.api.model.Version;
import org.junit.jupiter.api.Test;

class FingerprintsTest {

    private static final FieldName SIZE = new FieldName("Size");

    private static final FieldName PRIORITY = new FieldName("Priority");

    private static final Set<FieldName> BOARD = Set.of(SIZE, PRIORITY);

    static Issue issue() {
        return new Issue(
                new IssueRef("acme/app#1"),
                "app#0000000001",
                "#1",
                "acme/app#1",
                URI.create("https://github.com/acme/app/issues/1"),
                new ScopeRef("https://github.com/acme/app"),
                new Version("unset"),
                Instant.parse("2026-12-09T10:00:00Z"),
                Instant.parse("2026-12-01T09:00:00Z"),
                null,
                "Title",
                "Body",
                "Task",
                true,
                null,
                null,
                List.of("ann", "bob"),
                List.of("bug", "ui"),
                new IssueRef("acme/app#9"),
                List.of(new IssueRef("acme/app#2"), new IssueRef("acme/app#3")),
                List.of(new IssueRef("acme/app#4")),
                true,
                false,
                "Todo",
                List.of(),
                Map.of(
                        SIZE,
                        new FieldValue.Option("M"),
                        PRIORITY,
                        new FieldValue.Number(java.math.BigDecimal.ONE)),
                Map.of());
    }

    private static Issue with(final UnaryOperator<Issue> change) {
        return change.apply(issue());
    }

    private static Issue copy(
            final Issue i,
            final String title,
            final String body,
            final String type,
            final boolean open,
            final CloseReason reason,
            final List<String> assignees,
            final List<String> labels,
            final IssueRef parent,
            final List<IssueRef> children,
            final List<IssueRef> blockedBy,
            final boolean onBoard,
            final String column,
            final Map<FieldName, FieldValue> fields,
            final Instant updated) {
        return new Issue(
                i.ref(),
                i.sortKey(),
                i.shortName(),
                i.mention(),
                i.url(),
                i.scope(),
                i.version(),
                updated,
                i.created(),
                i.author(),
                title,
                body,
                type,
                open,
                i.closed(),
                reason,
                assignees,
                labels,
                parent,
                children,
                blockedBy,
                onBoard,
                i.archived(),
                column,
                i.movesTo(),
                fields,
                i.fieldsSet());
    }

    private static Issue changed(
            final String title,
            final String body,
            final String type,
            final boolean open,
            final CloseReason reason,
            final List<String> assignees,
            final List<String> labels,
            final IssueRef parent,
            final List<IssueRef> children,
            final List<IssueRef> blockedBy,
            final boolean onBoard,
            final String column,
            final Map<FieldName, FieldValue> fields) {
        return copy(
                issue(),
                title,
                body,
                type,
                open,
                reason,
                assignees,
                labels,
                parent,
                children,
                blockedBy,
                onBoard,
                column,
                fields,
                issue().updated());
    }

    private static Issue base() {
        final Issue i = issue();
        return changed(
                i.title(),
                i.body(),
                i.type(),
                i.open(),
                i.closeReason(),
                i.assignees(),
                i.labels(),
                i.parent(),
                i.children(),
                i.blockedBy(),
                i.onBoard(),
                i.column(),
                i.fields());
    }

    @Test
    void eachPartChangedIsNamedAloneAndNothingElse() {
        // Harm: a check that misses a change by someone else, so a write overwrites it, or one that
        // calls every write a conflict.
        final Issue i = base();
        final Version seen = Fingerprints.of(i);
        final List<IssueRef> kids = i.children();
        final Map<Issue, Part> cases = new java.util.LinkedHashMap<>();
        cases.put(
                changed(
                        "Other",
                        i.body(),
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        true,
                        "Todo",
                        i.fields()),
                Part.Own.TITLE);
        cases.put(
                changed(
                        i.title(),
                        "Other",
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        true,
                        "Todo",
                        i.fields()),
                Part.Own.BODY);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        "Bug",
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        true,
                        "Todo",
                        i.fields()),
                Part.Own.TYPE);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        false,
                        CloseReason.COMPLETED,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        true,
                        "Todo",
                        i.fields()),
                Part.Own.OPEN);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        List.of("ann"),
                        i.labels(),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        true,
                        "Todo",
                        i.fields()),
                Part.Own.ASSIGNEES);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        List.of("bug"),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        true,
                        "Todo",
                        i.fields()),
                Part.Own.LABELS);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        null,
                        kids,
                        i.blockedBy(),
                        true,
                        "Todo",
                        i.fields()),
                Part.Own.PARENT);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        List.of(kids.get(0)),
                        i.blockedBy(),
                        true,
                        "Todo",
                        i.fields()),
                Part.Own.CHILDREN);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        kids,
                        List.of(),
                        true,
                        "Todo",
                        i.fields()),
                Part.Own.BLOCKED_BY);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        false,
                        "Todo",
                        i.fields()),
                Part.Own.ON_BOARD);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        true,
                        "Done",
                        i.fields()),
                Part.Own.COLUMN);
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        true,
                        "Todo",
                        Map.of(
                                SIZE,
                                new FieldValue.Option("L"),
                                PRIORITY,
                                new FieldValue.Number(java.math.BigDecimal.ONE))),
                new Part.BoardField(SIZE));
        cases.put(
                changed(
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        kids,
                        i.blockedBy(),
                        true,
                        "Todo",
                        Map.of(SIZE, new FieldValue.Option("M"))),
                new Part.BoardField(PRIORITY));

        cases.forEach(
                (now, part) ->
                        assertThat(Fingerprints.changed(seen, now, BOARD))
                                .as("%s changed", part)
                                .containsExactly(part));
    }

    @Test
    void theSameChildrenInAnotherOrderGiveTheSameVersion() {
        // Harm: the cache lists an issue's children in its own order and GitHub in another, so a
        // version from the cache never matches a fresh read and every write under a story is
        // refused as a conflict.
        final Issue i = base();
        assertThat(i.children()).as("the base issue has children to reorder").hasSizeGreaterThan(1);
        final Issue reordered =
                copy(
                        i,
                        i.title(),
                        i.body(),
                        i.type(),
                        i.open(),
                        i.closeReason(),
                        i.assignees(),
                        i.labels(),
                        i.parent(),
                        i.children().reversed(),
                        i.blockedBy(),
                        i.onBoard(),
                        i.column(),
                        i.fields(),
                        i.updated());
        assertThat(Fingerprints.of(reordered))
                .as("the same version for the same children")
                .isEqualTo(Fingerprints.of(i));
        assertThat(Fingerprints.changed(Fingerprints.of(i), reordered, BOARD))
                .as("nothing changed")
                .isEmpty();
    }

    @Test
    void anIssueReadAgainUnchangedHasTheSameVersionWhateverItsListsOrderAndTime() {
        // Harm: an unchanged issue judged changed because GitHub listed its labels, assignees or
        // blockers in another order, or only its time moved.
        final Issue i = base();
        final Issue again =
                copy(
                        i,
                        i.title(),
                        i.body(),
                        i.type(),
                        true,
                        null,
                        List.of("bob", "ann"),
                        List.of("ui", "bug"),
                        i.parent(),
                        i.children(),
                        i.blockedBy(),
                        true,
                        "Todo",
                        i.fields(),
                        i.updated().plusSeconds(5));

        final Issue reordered =
                copy(
                        again,
                        again.title(),
                        again.body(),
                        again.type(),
                        true,
                        null,
                        again.assignees(),
                        again.labels(),
                        again.parent(),
                        again.children(),
                        again.blockedBy(),
                        true,
                        "Todo",
                        again.fields(),
                        i.updated());
        assertThat(Fingerprints.of(reordered))
                .as("the same version for the same time")
                .isEqualTo(Fingerprints.of(i));
        assertThat(Fingerprints.changed(Fingerprints.of(i), again, BOARD))
                .as("nothing changed")
                .isEmpty();
        assertThat(Fingerprints.of(again))
                .as("the same version when only the time moved, as a comment moves it")
                .isEqualTo(Fingerprints.of(i));
    }

    @Test
    void aVersionNotMadeHereNamesNothingAsUnchanged() {
        // Harm: a version of another format or a damaged one taken as "nothing changed".
        assertThat(Fingerprints.changed(new Version("v1:abc"), base(), BOARD))
                .as("unknown: every part may have changed")
                .isNull();
        assertThat(Fingerprints.changed(new Version("g2:!!"), base(), BOARD))
                .as("damaged")
                .isNull();
        assertThat(
                        Fingerprints.changed(
                                new Version("g1:" + Fingerprints.of(base()).value().substring(3)),
                                base(),
                                BOARD))
                .as("a version of the earlier form, which held the update time")
                .isNull();
    }
}
