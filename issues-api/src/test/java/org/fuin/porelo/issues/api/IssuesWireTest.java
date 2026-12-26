package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assertj.core.api.SoftAssertions;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.contracts.adapter.issues.Operation;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.UnreadableException;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.issues.api.command.BatchResult;
import org.fuin.porelo.issues.api.command.Command;
import org.fuin.porelo.issues.api.command.CommandResult;
import org.fuin.porelo.issues.api.command.Members;
import org.fuin.porelo.issues.api.command.Position;
import org.fuin.porelo.issues.api.model.Author;
import org.fuin.porelo.issues.api.model.Capability;
import org.fuin.porelo.issues.api.model.CloseReason;
import org.fuin.porelo.issues.api.model.Field;
import org.fuin.porelo.issues.api.model.FieldValue;
import org.fuin.porelo.issues.api.model.Issue;
import org.fuin.porelo.issues.api.model.IssueId;
import org.fuin.porelo.issues.api.model.IssueRef;
import org.fuin.porelo.issues.api.model.Part;
import org.fuin.porelo.issues.api.view.Related;
import org.fuin.porelo.issues.api.view.View;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** The mapping of every type of the interface to the wire and back. */
class IssuesWireTest {

    /**
     * How one type is written and read, the contract's record of it and an example of each of its
     * cases.
     *
     * @param record the contract's record of it
     * @param root the sealed type, or the type itself
     * @param write writes an example
     * @param read reads what was written
     * @param examples at least one example of each case
     * @param variant whether one struct holds all cases, each with its own members
     */
    private record Codec(
            Class<? extends WireRecord> record,
            Class<?> root,
            Function<Object, WireRecord> write,
            Function<Object, Object> read,
            List<?> examples,
            boolean variant) {}

    private static final List<Codec> CODECS = codecs();

    private static List<Codec> codecs() {
        final List<Codec> codecs = new ArrayList<>();
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.FieldValue.class,
                        FieldValue.class,
                        each -> IssuesWire.fieldValue((FieldValue) each),
                        each ->
                                IssuesWire.fieldValue(
                                        org.fuin.porelo.contracts.adapter.issues.FieldValue.read(
                                                        each)
                                                .orThrow()),
                        List.of(
                                new FieldValue.Text("t"),
                                new FieldValue.Number(new java.math.BigDecimal("-0.0010")),
                                new FieldValue.Option("L"),
                                new FieldValue.Date(java.time.LocalDate.parse("2026-12-31")),
                                new FieldValue.Iteration("Sprint 1")),
                        true));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.IssueId.class,
                        IssueId.class,
                        each -> IssuesWire.issueId((IssueId) each),
                        each ->
                                IssuesWire.issueId(
                                        org.fuin.porelo.contracts.adapter.issues.IssueId.read(each)
                                                .orThrow()),
                        List.of(IssuesExamples.REF, IssuesExamples.LOCAL),
                        true));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Part.class,
                        Part.class,
                        each -> IssuesWire.part((Part) each),
                        each ->
                                IssuesWire.part(
                                        org.fuin.porelo.contracts.adapter.issues.Part.read(each)
                                                .orThrow()),
                        IssuesExamples.parts(),
                        true));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Failure.class,
                        Failure.class,
                        each -> IssuesWire.failure((Failure) each),
                        each ->
                                IssuesWire.failure(
                                        org.fuin.porelo.contracts.adapter.issues.Failure.read(each)
                                                .orThrow()),
                        IssuesExamples.failures(),
                        true));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Command.class,
                        Command.class,
                        each -> IssuesWire.command((Command) each),
                        each ->
                                IssuesWire.command(
                                        org.fuin.porelo.contracts.adapter.issues.Command.read(each)
                                                .orThrow()),
                        IssuesExamples.commands(),
                        true));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.CommandResult.class,
                        CommandResult.class,
                        each -> IssuesWire.commandResult((CommandResult) each),
                        each ->
                                IssuesWire.commandResult(
                                        org.fuin.porelo.contracts.adapter.issues.CommandResult.read(
                                                        each)
                                                .orThrow()),
                        IssuesExamples.commandResults(),
                        true));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.BatchResult.class,
                        BatchResult.class,
                        each -> IssuesWire.batchResult((BatchResult) each),
                        each ->
                                IssuesWire.batchResult(
                                        org.fuin.porelo.contracts.adapter.issues.BatchResult.read(
                                                        each)
                                                .orThrow()),
                        IssuesExamples.batchResults(),
                        true));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Position.class,
                        Position.class,
                        each ->
                                Objects.requireNonNull(
                                        IssuesWire.command(
                                                        new Command.Rank(
                                                                IssuesExamples.C,
                                                                IssuesExamples.REF,
                                                                (Position) each))
                                                .position()),
                        each -> ((Command.Rank) command(rank(each))).position(),
                        IssuesExamples.positions(),
                        true));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Members.class,
                        Members.class,
                        each ->
                                Objects.requireNonNull(
                                        IssuesWire.command(
                                                        new Command.SetAssignees(
                                                                IssuesExamples.C,
                                                                IssuesExamples.REF,
                                                                castMembers(each)))
                                                .members()),
                        each -> ((Command.SetAssignees) command(assignees(each))).assignees(),
                        List.of(
                                new Members.Exactly<>(List.of("a")),
                                new Members.Changed<>(List.of("a"), List.of("b"))),
                        true));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Issue.class,
                        Issue.class,
                        each -> IssuesWire.issue((Issue) each),
                        each ->
                                IssuesWire.issue(
                                        org.fuin.porelo.contracts.adapter.issues.Issue.read(each)
                                                .orThrow()),
                        List.of(IssuesExamples.FULL, IssuesExamples.BARE),
                        false));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Author.class,
                        Author.class,
                        each -> IssuesWire.author((Author) each),
                        each ->
                                IssuesWire.author(
                                        org.fuin.porelo.contracts.adapter.issues.Author.read(each)
                                                .orThrow()),
                        List.of(IssuesExamples.AUTHOR),
                        false));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Schema.class,
                        org.fuin.porelo.issues.api.model.Schema.class,
                        each -> IssuesWire.schema((org.fuin.porelo.issues.api.model.Schema) each),
                        each ->
                                IssuesWire.schema(
                                        org.fuin.porelo.contracts.adapter.issues.Schema.read(each)
                                                .orThrow()),
                        List.of(
                                IssuesExamples.SCHEMA,
                                IssuesExamples.BARE_SCHEMA,
                                IssuesExamples.EMPTY_SCHEMA),
                        false));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Comment.class,
                        org.fuin.porelo.issues.api.model.Comment.class,
                        each -> IssuesWire.comment((org.fuin.porelo.issues.api.model.Comment) each),
                        each ->
                                IssuesWire.comment(
                                        org.fuin.porelo.contracts.adapter.issues.Comment.read(each)
                                                .orThrow()),
                        List.of(IssuesExamples.COMMENT, IssuesExamples.BARE_COMMENT),
                        false));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Label.class,
                        org.fuin.porelo.issues.api.model.Label.class,
                        each -> IssuesWire.label((org.fuin.porelo.issues.api.model.Label) each),
                        each ->
                                IssuesWire.label(
                                        org.fuin.porelo.contracts.adapter.issues.Label.read(each)
                                                .orThrow()),
                        List.of(
                                new org.fuin.porelo.issues.api.model.Label("a", "00ff00", "d"),
                                new org.fuin.porelo.issues.api.model.Label("b", null, null)),
                        false));
        codecs.add(
                new Codec(
                        org.fuin.porelo.contracts.adapter.issues.Batch.class,
                        org.fuin.porelo.issues.api.command.Batch.class,
                        each -> IssuesWire.batch((org.fuin.porelo.issues.api.command.Batch) each),
                        each ->
                                IssuesWire.batch(
                                        org.fuin.porelo.contracts.adapter.issues.Batch.read(each)
                                                .orThrow()),
                        List.of(IssuesExamples.batch("b1")),
                        false));
        return codecs;
    }

    @SuppressWarnings("unchecked")
    private static Members<String> castMembers(final Object each) {
        return (Members<String>) each;
    }

    private static Command command(final Object document) {
        return IssuesWire.command(
                org.fuin.porelo.contracts.adapter.issues.Command.read(document).orThrow());
    }

    private static Issue issue(final Object document) {
        return IssuesWire.issue(
                org.fuin.porelo.contracts.adapter.issues.Issue.read(document).orThrow());
    }

    private static Map<String, Object> rank(final Object position) {
        final Map<String, Object> command = new LinkedHashMap<>();
        command.put("id", "c1");
        command.put("kind", "rank");
        command.put("issue", Map.of("ref", "acme/app#12"));
        command.put("position", position);
        return command;
    }

    private static Map<String, Object> assignees(final Object members) {
        final Map<String, Object> command = new LinkedHashMap<>();
        command.put("id", "c1");
        command.put("kind", "setAssignees");
        command.put("issue", Map.of("ref", "acme/app#12"));
        command.put("members", members);
        return command;
    }

    /** What reaches the other side of a socket: the JSON text of a map, parsed again. */
    private static Object onTheWire(final WireRecord written) {
        return Json.parseExact(Json.write(written.toDocument()));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> struct(final WireRecord written) {
        return (Map<String, Object>) onTheWire(written);
    }

    /** The members a record of the contract must have: those it does not mark nullable. */
    private static Set<String> required(final Class<? extends WireRecord> record) {
        final Set<String> out = new LinkedHashSet<>();
        for (final RecordComponent each : record.getRecordComponents()) {
            if (!each.getAnnotatedType().isAnnotationPresent(Nullable.class)) {
                out.add(each.getName());
            }
        }
        return out;
    }

    private static Set<Class<?>> leaves(final Class<?> type) {
        final Set<Class<?>> out = new LinkedHashSet<>();
        if (type.isSealed()) {
            for (final Class<?> permitted : type.getPermittedSubclasses()) {
                out.addAll(leaves(permitted));
            }
        } else {
            out.add(type);
        }
        return out;
    }

    private static Set<Class<?>> sealedBeneath(final Class<?> type) {
        final Set<Class<?>> out = new LinkedHashSet<>();
        if (type.isSealed()) {
            out.add(type);
            for (final Class<?> permitted : type.getPermittedSubclasses()) {
                out.addAll(sealedBeneath(permitted));
            }
        }
        return out;
    }

    @Test
    void aSchemaOfNoCapabilityIsWrittenAsAnEmptyListAndReadBackEmpty() {
        // Harm: a tracker that offers no capability cannot answer its board's schema at all.
        final org.fuin.porelo.issues.api.model.Schema none =
                new org.fuin.porelo.issues.api.model.Schema(
                        IssuesExamples.SCHEMA.columns(),
                        IssuesExamples.SCHEMA.fields(),
                        IssuesExamples.SCHEMA.types(),
                        IssuesExamples.SCHEMA.scopes(),
                        Set.of(),
                        IssuesExamples.SCHEMA.limits(),
                        IssuesExamples.SCHEMA.defaultLabels(),
                        IssuesExamples.SCHEMA.priority());

        final Map<String, Object> written = struct(IssuesWire.schema(none));

        assertThat(written.get("capabilities")).as("an empty list").isEqualTo(List.of());
        assertThat(
                        IssuesWire.schema(
                                        org.fuin.porelo.contracts.adapter.issues.Schema.read(
                                                        written)
                                                .orThrow())
                                .capabilities())
                .as("read back empty")
                .isEmpty();
    }

    @Test
    void everySealedTypeOfTheModelViewAndCommandPackagesIsMappedOrServedByAMethod()
            throws IOException, URISyntaxException, ClassNotFoundException {
        // Harm: a new sealed type is added to the interface and nobody writes its wire mapping.
        final Path classes =
                Path.of(
                        IssuesWire.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());
        final Set<Class<?>> found = new LinkedHashSet<>();
        for (final String pack : List.of("model", "view", "command")) {
            try (Stream<Path> files =
                    Files.walk(classes.resolve("org/fuin/porelo/issues/api").resolve(pack))) {
                for (final Path file :
                        files.filter(each -> each.toString().endsWith(".class")).toList()) {
                    final String relative = classes.relativize(file).toString();
                    final Class<?> type =
                            Class.forName(
                                    relative.substring(0, relative.length() - ".class".length())
                                            .replace('/', '.')
                                            .replace('\\', '.'));
                    if (type.isSealed()) {
                        found.add(type);
                    }
                }
            }
        }
        final Set<Class<?>> mapped = new LinkedHashSet<>();
        for (final Codec codec : CODECS) {
            mapped.addAll(sealedBeneath(codec.root()));
        }
        mapped.addAll(sealedBeneath(View.class));
        for (final Class<?> type : found) {
            assertThat(mapped)
                    .as(
                            "%s is a sealed type of the interface with no codec in this test",
                            type.getName())
                    .contains(type);
        }
        assertThat(found).as("the scan found the sealed types of the packages").isNotEmpty();
    }

    @Test
    void everyCaseOfEverySealedTypeHasAnExample() {
        // Harm: a case is added and left unmapped because no test ever builds one.
        for (final Codec codec : CODECS) {
            final Set<Class<?>> exampled =
                    codec.examples().stream().map(Object::getClass).collect(Collectors.toSet());
            for (final Class<?> leaf : leaves(codec.root())) {
                assertThat(exampled)
                        .as(
                                "%s has no example of the case %s",
                                codec.record().getSimpleName(), leaf.getName())
                        .contains(leaf);
                if (leaf.isEnum()) {
                    for (final Object constant : leaf.getEnumConstants()) {
                        assertThat(List.<Object>copyOf(codec.examples()))
                                .as(
                                        "%s has no example of %s",
                                        codec.record().getSimpleName(), constant)
                                .contains(constant);
                    }
                }
            }
        }
        for (final Class<?> leaf : List.of(Failure.class, CommandResult.class, BatchResult.class)) {
            assertThat(leaves(leaf)).as("the walk reaches the cases of %s", leaf).isNotEmpty();
        }
    }

    @Test
    void everyMemberOfEveryRecordIsWrittenByAnExample() {
        // Harm: the contract gains a member, the mapping leaves it out and what a tracker said
        // there
        // is lost without a word.
        final Map<Class<?>, Set<String>> written = new HashMap<>();
        for (final Codec codec : CODECS) {
            for (final Object example : codec.examples()) {
                collect(codec.write().apply(example), written);
            }
        }
        final SoftAssertions softly = new SoftAssertions();
        written.forEach(
                (record, members) ->
                        softly.assertThat(members)
                                .as("the members of %s with a value", record.getSimpleName())
                                .containsExactlyInAnyOrderElementsOf(
                                        Arrays.stream(record.getRecordComponents())
                                                .map(RecordComponent::getName)
                                                .toList()));
        softly.assertAll();
        assertThat(written.keySet())
                .as("the records of the codecs and those they hold")
                .hasSizeGreaterThan(CODECS.size());
    }

    /** Notes the members with a value of a record and of every record it holds. */
    private static void collect(
            final @Nullable Object value, final Map<Class<?>, Set<String>> written) {
        switch (value) {
            case WireRecord record -> {
                final Set<String> members =
                        written.computeIfAbsent(record.getClass(), any -> new LinkedHashSet<>());
                for (final RecordComponent each : record.getClass().getRecordComponents()) {
                    final @Nullable Object held;
                    try {
                        held = each.getAccessor().invoke(record);
                    } catch (ReflectiveOperationException ex) {
                        throw new AssertionError("Cannot read " + each, ex);
                    }
                    if (held != null) {
                        members.add(each.getName());
                        collect(held, written);
                    }
                }
            }
            case List<?> list -> list.forEach(each -> collect(each, written));
            case Map<?, ?> map -> map.values().forEach(each -> collect(each, written));
            case null, default -> {}
        }
    }

    @Test
    void everyViewCaseIsServedByACallOfTheContract() {
        // Harm: a view is added that no call of the contract can carry.
        final Map<Class<?>, Operation> served =
                Map.of(
                        View.BoardSchema.class, Operation.SCHEMA,
                        View.WholeBoard.class, Operation.WHOLE_BOARD,
                        View.Reload.class, Operation.RELOAD,
                        View.Unlisted.class, Operation.UNLISTED,
                        View.Issues.class, Operation.ISSUES,
                        View.ChangedSince.class, Operation.CHANGED_SINCE,
                        View.Comments.class, Operation.COMMENTS,
                        View.Labels.class, Operation.LABELS);
        assertThat(leaves(View.class)).as("the views").isEqualTo(served.keySet());
    }

    @Test
    void everyExampleOfEveryCaseSurvivesTheWireAsJson() {
        // Harm: a value changes on its way through the JSON text, such as a decimal losing its
        // scale.
        for (final Codec codec : CODECS) {
            for (final Object example : codec.examples()) {
                final Object read = codec.read().apply(onTheWire(codec.write().apply(example)));
                assertThat(read)
                        .as(
                                "%s: %s written, sent and read",
                                codec.record().getSimpleName(), example)
                        .isEqualTo(example);
            }
        }
    }

    @Test
    void theKindsOfTheContractAreExactlyTheKindsWritten() {
        // Harm: the contract names a case the Java types lack, or the mapping writes one twice.
        for (final Codec codec : CODECS) {
            final Set<String> kinds = kinds(codec.record());
            if (!codec.variant() || kinds.isEmpty()) {
                continue;
            }
            final Set<String> written = new LinkedHashSet<>();
            for (final Object example : codec.examples()) {
                written.add((String) struct(codec.write().apply(example)).get("kind"));
            }
            assertThat(written)
                    .as("the kinds of %s", codec.record().getSimpleName())
                    .isEqualTo(kinds);
        }
    }

    /** The words of a record's member {@code kind}, none when it has no such member. */
    private static Set<String> kinds(final Class<? extends WireRecord> record) {
        for (final RecordComponent each : record.getRecordComponents()) {
            if (each.getName().equals("kind")) {
                return texts(each.getType());
            }
        }
        return Set.of();
    }

    /** The texts of a contract's enumeration. */
    private static Set<String> texts(final Class<?> words) {
        final Set<String> out = new LinkedHashSet<>();
        for (final Object each : words.getEnumConstants()) {
            try {
                out.add((String) words.getMethod("text").invoke(each));
            } catch (ReflectiveOperationException ex) {
                throw new AssertionError(words + " has no text()", ex);
            }
        }
        return out;
    }

    @Test
    void everyEnumerationOfTheContractIsTheJavaConstantsByTheirWireNames() {
        // Harm: a constant is renamed on one side only and every value of it is refused at run
        // time.
        assertThat(texts(org.fuin.porelo.contracts.adapter.issues.Standing.class))
                .as("an author's standing")
                .isEqualTo(wireNames(Author.Standing.class));
        assertThat(texts(org.fuin.porelo.contracts.adapter.issues.FieldKind.class))
                .as("a field's kind")
                .isEqualTo(wireNames(Field.Kind.class));
        assertThat(texts(org.fuin.porelo.contracts.adapter.issues.Capability.class))
                .as("a schema's capabilities")
                .isEqualTo(wireNames(Capability.class));
        assertThat(texts(org.fuin.porelo.contracts.adapter.issues.CloseReason.class))
                .as("an issue's close reason")
                .isEqualTo(wireNames(CloseReason.class));
        assertThat(texts(org.fuin.porelo.contracts.adapter.issues.CloseReason.class))
                .as("a close command's reason")
                .isEqualTo(wireNames(CloseReason.class));
        assertThat(texts(org.fuin.porelo.contracts.adapter.issues.Related.class))
                .as("what an issues read asks with")
                .isEqualTo(wireNames(Related.class));
        final Set<String> parts = new LinkedHashSet<>(wireNames(Part.Own.class));
        parts.add("boardField");
        assertThat(texts(org.fuin.porelo.contracts.adapter.issues.PartKind.class))
                .as("a part's kind")
                .isEqualTo(parts);
    }

    private static Set<String> wireNames(final Class<? extends Enum<?>> type) {
        return Arrays.stream(type.getEnumConstants())
                .map(IssuesWire::wire)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    @Test
    void eachFailureIsTheErrorOfItsCaseAndComesBackAsTheSameFailure() {
        // Harm: a failure of a read crosses the wire as another error, or changes on the way.
        for (final Failure failure : IssuesExamples.failures()) {
            final ContractException error = IssuesWire.error(failure);
            assertThat(error.error())
                    .as("the error of %s", failure)
                    .isEqualTo(failure.getClass().getSimpleName());
            assertThat(IssuesWire.failure(error.error(), sent(error)))
                    .as("the failure %s as an error and back", failure)
                    .isEqualTo(failure);
        }
        assertThat(IssuesWire.failure("Failed", Map.of()))
                .as("an error that is none of the contract's failures")
                .isNull();
    }

    /** An error's parameters as the other side of a socket reads them. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> sent(final ContractException error) {
        return (Map<String, Object>) Json.parseExact(Json.write(error.parameters()));
    }

    @Test
    void aWaitOfPartOfASecondIsRoundedUpSoNobodyAsksAgainTooEarly() {
        // Harm: a caller told to wait 0 seconds asks again at once and is limited again.
        final Failure failure = new Failure.RateLimited(Duration.ofMillis(1500), "Slow down");
        assertThat(
                        IssuesWire.failure(
                                IssuesWire.error(failure).error(), sent(IssuesWire.error(failure))))
                .as("one and a half seconds becomes two")
                .isEqualTo(new Failure.RateLimited(Duration.ofSeconds(2), "Slow down"));
    }

    @Test
    void anUnknownKindIsRefusedByEveryStructThatHasOne() {
        // Harm: an unknown case is read as some default and the caller acts on what was never said.
        for (final Codec codec : CODECS) {
            if (!codec.variant() || kinds(codec.record()).isEmpty()) {
                continue;
            }
            for (final Object example : codec.examples()) {
                final Map<String, Object> written = struct(codec.write().apply(example));
                written.put("kind", "bogus");
                assertThatThrownBy(() -> codec.read().apply(written))
                        .as("%s of the kind bogus", codec.record().getSimpleName())
                        .isInstanceOf(UnreadableException.class)
                        .hasMessageNotContaining("bogus");
            }
        }
    }

    @Test
    void anUnknownConstantInAnyOtherEnumerationIsRefused() {
        // Harm: an unknown standing, close reason, capability or field kind is read as a default.
        final Map<String, Object> issue = struct(IssuesWire.issue(IssuesExamples.FULL));
        issue.put("closeReason", "bogus");
        assertThatThrownBy(() -> issue(issue))
                .as("an issue's close reason")
                .isInstanceOf(UnreadableException.class)
                .hasMessageNotContaining("bogus");
        final Map<String, Object> standing = struct(IssuesWire.author(IssuesExamples.AUTHOR));
        standing.put("standing", "bogus");
        assertThatThrownBy(
                        () ->
                                org.fuin.porelo.contracts.adapter.issues.Author.read(standing)
                                        .orThrow())
                .as("an author's standing")
                .isInstanceOf(UnreadableException.class)
                .hasMessageNotContaining("bogus");
        final Map<String, Object> schema = struct(IssuesWire.schema(IssuesExamples.SCHEMA));
        final List<Object> capabilities = new ArrayList<>((List<?>) schema.get("capabilities"));
        capabilities.add("bogus");
        schema.put("capabilities", capabilities);
        assertThatThrownBy(
                        () ->
                                org.fuin.porelo.contracts.adapter.issues.Schema.read(schema)
                                        .orThrow())
                .as("a schema's capability")
                .isInstanceOf(UnreadableException.class)
                .hasMessageNotContaining("bogus");
        final Map<String, Object> kinds = struct(IssuesWire.schema(IssuesExamples.SCHEMA));
        final Map<String, Object> field = new LinkedHashMap<>(first(kinds.get("fields")));
        field.put("kind", "bogus");
        kinds.put("fields", List.of(field));
        assertThatThrownBy(
                        () -> org.fuin.porelo.contracts.adapter.issues.Schema.read(kinds).orThrow())
                .as("a field's kind")
                .isInstanceOf(UnreadableException.class)
                .hasMessageNotContaining("bogus");
        final Map<String, Object> related =
                struct(
                        new org.fuin.porelo.contracts.adapter.issues.IssuesRequest(
                                new org.fuin.porelo.contracts.adapter.issues.Access(null, "t"),
                                "b",
                                List.of(),
                                List.of()));
        related.put("related", List.of("bogus"));
        assertThatThrownBy(
                        () ->
                                org.fuin.porelo.contracts.adapter.issues.IssuesRequest.read(related)
                                        .orThrow())
                .as("what an issues read asks with")
                .isInstanceOf(UnreadableException.class)
                .hasMessageNotContaining("bogus");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> first(final Object list) {
        return (Map<String, Object>) ((List<?>) list).getFirst();
    }

    @Test
    void aRequiredMemberMissingFromAnExampleIsRefusedNeverANullPointer() {
        // Harm: a missing member reaches a record as null and surfaces far away as a
        // NullPointerException.
        final Map<Class<?>, Set<String>> optionalHere =
                Map.of(
                        org.fuin.porelo.contracts.adapter.issues.Command.class,
                                Set.of("parent", "value"),
                        org.fuin.porelo.contracts.adapter.issues.Failure.class, Set.of("part"),
                        org.fuin.porelo.contracts.adapter.issues.BatchResult.class,
                                Set.of("command"));
        for (final Codec codec : CODECS) {
            for (final Object example : codec.examples()) {
                final Map<String, Object> written = struct(codec.write().apply(example));
                for (final String member : written.keySet()) {
                    final boolean optional =
                            codec.variant()
                                    ? optionalHere
                                                    .getOrDefault(codec.record(), Set.of())
                                                    .contains(member)
                                            || "createIssue".equals(written.get("kind"))
                                                    && "type".equals(member)
                                    : !required(codec.record()).contains(member);
                    if (optional) {
                        continue;
                    }
                    final Map<String, Object> without = new LinkedHashMap<>(written);
                    without.remove(member);
                    assertThatThrownBy(() -> codec.read().apply(without))
                            .as(
                                    "%s without %s: %s",
                                    codec.record().getSimpleName(), member, written)
                            // The reader refuses a wrong shape, the mapping what the kind needs.
                            .isInstanceOfAny(UnreadableException.class, BuildReaderException.class);
                }
            }
        }
    }

    @Test
    void aMemberOfTheWrongShapeIsRefusedNeverANullPointer() {
        // Harm: a text where a list stands, or the reverse, is cast and fails with a
        // ClassCastException.
        final Map<String, Object> issue = struct(IssuesWire.issue(IssuesExamples.FULL));
        for (final String member : required(org.fuin.porelo.contracts.adapter.issues.Issue.class)) {
            final Map<String, Object> wrong = new LinkedHashMap<>(issue);
            wrong.put(member, issue.get(member) instanceof String ? List.of("x") : "x");
            assertThatThrownBy(() -> issue(wrong))
                    .as("an issue with %s of the wrong shape", member)
                    // The reader refuses a wrong shape, the mapping what the kind needs.
                    .isInstanceOfAny(UnreadableException.class, BuildReaderException.class);
            final Map<String, Object> nothing = new LinkedHashMap<>(issue);
            nothing.put(member, null);
            assertThatThrownBy(() -> issue(nothing))
                    .as("an issue with %s null", member)
                    // The reader refuses a wrong shape, the mapping what the kind needs.
                    .isInstanceOfAny(UnreadableException.class, BuildReaderException.class);
        }
        for (final Codec codec : CODECS) {
            for (final Object hostile :
                    Arrays.asList(null, "text", 5L, true, List.of(), new HashMap<>())) {
                assertThatThrownBy(() -> codec.read().apply(hostile))
                        .as("%s read from %s", codec.record().getSimpleName(), hostile)
                        // The reader refuses a wrong shape, the mapping what the kind needs.
                        .isInstanceOfAny(UnreadableException.class, BuildReaderException.class);
            }
        }
    }

    @Test
    void aValueTheTypeRefusesIsRefusedAsMalformedNotAsAnIllegalArgument() {
        // Harm: a blank reference or a rank expectation from the wire escapes as the record's own
        // exception.
        final Map<String, Object> issue = struct(IssuesWire.issue(IssuesExamples.FULL));
        issue.put("ref", "");
        assertThatThrownBy(() -> issue(issue))
                .as("a blank issue reference")
                .isInstanceOf(BuildReaderException.class);
        issue.put("ref", "has a space");
        assertThatThrownBy(() -> issue(issue))
                .as("a reference beyond the contract's characters")
                .isInstanceOf(BuildReaderException.class);
        for (final Map.Entry<String, List<String>> bad :
                Map.of(
                                "ref", List.of("app:1", "app@1", "a,b", "x".repeat(201)),
                                "sortKey", List.of("", "\u00e4", "x".repeat(201)),
                                "shortName", List.of("", "two\nlines", "x".repeat(201)),
                                "mention", List.of("", "a b", "-a", "a..b", "x".repeat(201)))
                        .entrySet()) {
            for (final String text : bad.getValue()) {
                final Map<String, Object> named = struct(IssuesWire.issue(IssuesExamples.FULL));
                named.put(bad.getKey(), text);
                assertThatThrownBy(() -> issue(named))
                        .as("the %s '%s'", bad.getKey(), text)
                        .isInstanceOf(BuildReaderException.class);
            }
        }
        final Map<String, Object> updated = struct(IssuesWire.issue(IssuesExamples.FULL));
        updated.put("updated", "yesterday");
        assertThatThrownBy(() -> issue(updated))
                .as("a time that is none")
                .isInstanceOf(BuildReaderException.class);
        final Map<String, Object> number =
                struct(IssuesWire.fieldValue(new FieldValue.Number(java.math.BigDecimal.ONE)));
        number.put("value", "one");
        assertThatThrownBy(
                        () ->
                                IssuesWire.fieldValue(
                                        org.fuin.porelo.contracts.adapter.issues.FieldValue.read(
                                                        number)
                                                .orThrow()))
                .as("a number that is none")
                .isInstanceOf(BuildReaderException.class);
        final Map<String, Object> batch = struct(IssuesWire.batch(IssuesExamples.batch("b1")));
        final Map<String, Object> rank = new LinkedHashMap<>(first(batch.get("expectations")));
        rank.put("parts", List.of(Map.of("kind", "rank")));
        batch.put("expectations", List.of(rank));
        assertThatThrownBy(
                        () ->
                                IssuesWire.batch(
                                        org.fuin.porelo.contracts.adapter.issues.Batch.read(batch)
                                                .orThrow()))
                .as("an expectation naming the rank")
                .isInstanceOf(BuildReaderException.class);
        batch.put("commands", List.of());
        assertThatThrownBy(
                        () ->
                                IssuesWire.batch(
                                        org.fuin.porelo.contracts.adapter.issues.Batch.read(batch)
                                                .orThrow()))
                .as("a batch without a command")
                .isInstanceOf(BuildReaderException.class);
    }

    @Test
    void anIssueIdThatSetsBothOrNeitherOfRefAndLocalIsRefused() {
        // Harm: an issue id naming two issues, or none, is read as one of them.
        for (final Map<String, Object> id :
                List.of(
                        Map.<String, Object>of(),
                        Map.<String, Object>of("ref", "a#1", "local", "x"))) {
            assertThatThrownBy(
                            () ->
                                    IssuesWire.issueId(
                                            org.fuin.porelo.contracts.adapter.issues.IssueId.read(
                                                            id)
                                                    .orThrow()))
                    .as("an issue id of %s", id)
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void membersThatSetBothExactlyAndAddedOrOnlyOneOfAddedAndRemovedAreRefused() {
        // Harm: a command both replacing and adding members is carried out as one of them.
        for (final Map<String, Object> members :
                List.of(
                        Map.<String, Object>of(),
                        Map.<String, Object>of("exactly", List.of(), "added", List.of()),
                        Map.<String, Object>of("added", List.of("a")),
                        Map.<String, Object>of("removed", List.of("a")))) {
            assertThatThrownBy(() -> command(assignees(members)))
                    .as("members of %s", members)
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void aWaitBelowZeroIsRefused() {
        // Harm: a caller told to wait less than nothing asks again at once and is limited again.
        final Map<String, Object> written =
                struct(IssuesWire.failure(new Failure.RateLimited(Duration.ofSeconds(1), "m")));
        written.put("retryAfter", -1L);
        assertThatThrownBy(
                        () ->
                                IssuesWire.failure(
                                        org.fuin.porelo.contracts.adapter.issues.Failure.read(
                                                        written)
                                                .orThrow()))
                .as("a wait of -1 seconds")
                .isInstanceOf(BuildReaderException.class);
    }

    @Test
    void aPartOfTheIssueItselfThatNamesABoardFieldIsRefused() {
        // Harm: a conflict on a board's field is shown as one on the title.
        final Map<String, Object> written = struct(IssuesWire.part(Part.Own.TITLE));
        written.put("field", "Size");
        assertThatThrownBy(
                        () ->
                                IssuesWire.part(
                                        org.fuin.porelo.contracts.adapter.issues.Part.read(written)
                                                .orThrow()))
                .as("the title naming a field")
                .isInstanceOf(BuildReaderException.class);
    }

    @Test
    void aPositionBeforeOrAfterNamingNoIssueIsRefused() {
        // Harm: a rank before nothing is carried out as a rank to the top.
        for (final String kind : List.of("before", "after")) {
            assertThatThrownBy(() -> command(rank(Map.of("kind", kind))))
                    .as("a position of the kind %s without an issue", kind)
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void aCreateIssueWhoseIssueIsNoLocalIdIsRefused() {
        // Harm: a new issue made under the reference of an old one.
        final Map<String, Object> create =
                struct(
                        IssuesWire.command(
                                new Command.CreateIssue(
                                        IssuesExamples.C,
                                        IssuesExamples.LOCAL,
                                        IssuesExamples.SCOPE,
                                        "T",
                                        "B",
                                        null)));
        create.put("issue", Map.of("ref", "acme/app#12"));
        assertThatThrownBy(() -> command(create))
                .as("a createIssue naming a reference")
                .isInstanceOf(BuildReaderException.class);
    }

    @Test
    void anIssueBeyondOneMebibyteIsRefusedOnBothSides() {
        // Harm: one issue fills the memory of the process that reads it.
        final Issue huge = IssuesExamples.sized(1, 1024 * 1024 + 1);
        assertThatThrownBy(() -> IssuesWire.issue(huge))
                .as("writing an issue of more than 1 MiB")
                .isInstanceOf(IllegalArgumentException.class);
        final Map<String, Object> written =
                new LinkedHashMap<>(struct(IssuesWire.issue(IssuesExamples.sized(1, 10))));
        written.put("body", "x".repeat(1024 * 1024 + 1));
        assertThatThrownBy(() -> issue(written))
                .as("reading an issue of more than 1 MiB")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("1 MiB");
    }

    @Test
    void aReferenceBeyondTheContractsCharactersIsRefusedWhenWrittenAndWhenRead() {
        // Harm: a reference with a path or a space reaches an address built from it.
        final Issue odd = IssuesExamples.issue("acme/app#1", "t", "b", false);
        final Issue bad =
                new Issue(
                        new IssueRef("a b"),
                        odd.sortKey(),
                        odd.shortName(),
                        odd.mention(),
                        odd.url(),
                        odd.scope(),
                        odd.version(),
                        odd.updated(),
                        odd.created(),
                        odd.author(),
                        odd.title(),
                        odd.body(),
                        odd.type(),
                        odd.open(),
                        odd.closed(),
                        odd.closeReason(),
                        odd.assignees(),
                        odd.labels(),
                        odd.parent(),
                        odd.children(),
                        odd.blockedBy(),
                        odd.onBoard(),
                        odd.archived(),
                        odd.column(),
                        odd.movesTo(),
                        odd.fields(),
                        odd.fieldsSet());
        assertThatThrownBy(() -> IssuesWire.issue(bad))
                .as("writing an issue whose reference has a space")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> IssuesWire.token("x".repeat(257)))
                .as("a change token of 257 characters")
                .isInstanceOf(BuildReaderException.class);
        assertThatThrownBy(() -> IssuesWire.token("line\nbreak"))
                .as("a change token with a control character")
                .isInstanceOf(BuildReaderException.class);
    }

    @Test
    void aFailureScrubbedOfTheTokenHoldsItNowhere() {
        // Harm: a tracker's message echoing the lent token reaches a log.
        for (final Failure failure :
                List.of(
                        new Failure.RateLimited(Duration.ofSeconds(1), "has secret in it"),
                        new Failure.NotFound("secret", "has secret in it"),
                        new Failure.Invalid(null, "secret"),
                        new Failure.Internal("secret"))) {
            assertThat(IssuesWire.scrubbed(failure, "secret").toString())
                    .as("%s without the token", failure)
                    .doesNotContain("secret");
        }
    }
}
