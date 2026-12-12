package org.fuin.porelo.issues.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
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
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.fuin.porelo.build.api.BuildReaderException;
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
import org.fuin.porelo.wire.Json;
import org.junit.jupiter.api.Test;

/** The mapping of every type of the interface to the wire and back. */
class IssuesWireTest {

    private static final Idl IDL = Idl.parse(IssuesContract.idl());

    /**
     * How one type is written and read, the declaration the description makes of it and an example
     * of each of its cases.
     *
     * @param declaration the description's declaration of it
     * @param root the sealed type, or the type itself
     * @param write writes an example
     * @param read reads what was written
     * @param examples at least one example of each case
     * @param variant whether one struct holds all cases, each with its own members
     */
    private record Codec(
            String declaration,
            Class<?> root,
            Function<Object, Object> write,
            Function<Object, Object> read,
            List<?> examples,
            boolean variant) {}

    private static final List<Codec> CODECS = codecs();

    private static List<Codec> codecs() {
        final List<Codec> codecs = new ArrayList<>();
        codecs.add(
                new Codec(
                        "type FieldValue",
                        FieldValue.class,
                        each -> IssuesWire.fieldValue((FieldValue) each),
                        IssuesWire::fieldValue,
                        List.of(
                                new FieldValue.Text("t"),
                                new FieldValue.Number(new java.math.BigDecimal("-0.0010")),
                                new FieldValue.Option("L"),
                                new FieldValue.Date(java.time.LocalDate.parse("2026-12-31")),
                                new FieldValue.Iteration("Sprint 1")),
                        true));
        codecs.add(
                new Codec(
                        "type IssueId",
                        IssueId.class,
                        each -> IssuesWire.issueId((IssueId) each),
                        IssuesWire::issueId,
                        List.of(IssuesExamples.REF, IssuesExamples.LOCAL),
                        true));
        codecs.add(
                new Codec(
                        "type Part",
                        Part.class,
                        each -> IssuesWire.part((Part) each),
                        IssuesWire::part,
                        IssuesExamples.parts(),
                        true));
        codecs.add(
                new Codec(
                        "type Failure",
                        Failure.class,
                        each -> IssuesWire.failure((Failure) each),
                        IssuesWire::failure,
                        IssuesExamples.failures(),
                        true));
        codecs.add(
                new Codec(
                        "type Command",
                        Command.class,
                        each -> IssuesWire.command((Command) each),
                        IssuesWire::command,
                        IssuesExamples.commands(),
                        true));
        codecs.add(
                new Codec(
                        "type CommandResult",
                        CommandResult.class,
                        each -> IssuesWire.commandResult((CommandResult) each),
                        IssuesWire::commandResult,
                        IssuesExamples.commandResults(),
                        true));
        codecs.add(
                new Codec(
                        "type BatchResult",
                        BatchResult.class,
                        each -> IssuesWire.batchResult((BatchResult) each),
                        IssuesWire::batchResult,
                        IssuesExamples.batchResults(),
                        true));
        codecs.add(
                new Codec(
                        "type Position",
                        Position.class,
                        each ->
                                IssuesWire.object(
                                        IssuesWire.command(
                                                        new Command.Rank(
                                                                IssuesExamples.C,
                                                                IssuesExamples.REF,
                                                                (Position) each))
                                                .get("position"),
                                        "position"),
                        each -> ((Command.Rank) IssuesWire.command(rank(each))).position(),
                        IssuesExamples.positions(),
                        true));
        codecs.add(
                new Codec(
                        "type Members",
                        Members.class,
                        each ->
                                IssuesWire.object(
                                        IssuesWire.command(
                                                        new Command.SetAssignees(
                                                                IssuesExamples.C,
                                                                IssuesExamples.REF,
                                                                castMembers(each)))
                                                .get("members"),
                                        "members"),
                        each ->
                                ((Command.SetAssignees) IssuesWire.command(assignees(each)))
                                        .assignees(),
                        List.of(
                                new Members.Exactly<>(List.of("a")),
                                new Members.Changed<>(List.of("a"), List.of("b"))),
                        true));
        codecs.add(
                new Codec(
                        "type Issue",
                        Issue.class,
                        each -> IssuesWire.issue((Issue) each),
                        IssuesWire::issue,
                        List.of(IssuesExamples.FULL, IssuesExamples.BARE),
                        false));
        codecs.add(
                new Codec(
                        "type Author",
                        Author.class,
                        each -> IssuesWire.author((Author) each),
                        IssuesWire::author,
                        List.of(IssuesExamples.AUTHOR),
                        false));
        codecs.add(
                new Codec(
                        "type Schema",
                        org.fuin.porelo.issues.api.model.Schema.class,
                        each -> IssuesWire.schema((org.fuin.porelo.issues.api.model.Schema) each),
                        IssuesWire::schema,
                        List.of(IssuesExamples.SCHEMA),
                        false));
        codecs.add(
                new Codec(
                        "type Comment",
                        org.fuin.porelo.issues.api.model.Comment.class,
                        each -> IssuesWire.comment((org.fuin.porelo.issues.api.model.Comment) each),
                        IssuesWire::comment,
                        List.of(IssuesExamples.COMMENT, IssuesExamples.BARE_COMMENT),
                        false));
        codecs.add(
                new Codec(
                        "type Label",
                        org.fuin.porelo.issues.api.model.Label.class,
                        each -> IssuesWire.label((org.fuin.porelo.issues.api.model.Label) each),
                        IssuesWire::label,
                        List.of(
                                new org.fuin.porelo.issues.api.model.Label("a", "00ff00", "d"),
                                new org.fuin.porelo.issues.api.model.Label("b", null, null)),
                        false));
        codecs.add(
                new Codec(
                        "type Batch",
                        org.fuin.porelo.issues.api.command.Batch.class,
                        each -> IssuesWire.batch((org.fuin.porelo.issues.api.command.Batch) each),
                        IssuesWire::batch,
                        List.of(IssuesExamples.batch("b1")),
                        false));
        return codecs;
    }

    @SuppressWarnings("unchecked")
    private static Members<String> castMembers(final Object each) {
        return (Members<String>) each;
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
    private static Object onTheWire(final Object written) {
        return Json.parseExact(Json.write(written));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> struct(final Object written) {
        return (Map<String, Object>) onTheWire(written);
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
                        IssuesExamples.SCHEMA.limits());

        final Map<String, Object> written = struct(IssuesWire.schema(none));

        assertThat(written.get("capabilities")).as("an empty list").isEqualTo(List.of());
        assertThat(IssuesWire.schema(written).capabilities()).as("read back empty").isEmpty();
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
                        .as("%s has no example of the case %s", codec.declaration(), leaf.getName())
                        .contains(leaf);
                if (leaf.isEnum()) {
                    for (final Object constant : leaf.getEnumConstants()) {
                        assertThat(List.<Object>copyOf(codec.examples()))
                                .as("%s has no example of %s", codec.declaration(), constant)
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
    void everyViewCaseIsServedByAMethodTheDescriptionDeclares() {
        // Harm: a view is added that no method of the description can carry.
        final Map<Class<?>, String> served =
                Map.of(
                        View.BoardSchema.class, "Schema",
                        View.WholeBoard.class, "WholeBoard",
                        View.Reload.class, "Reload",
                        View.Unlisted.class, "Unlisted",
                        View.Issues.class, "Issues",
                        View.ChangedSince.class, "ChangedSince",
                        View.Comments.class, "Comments",
                        View.Labels.class, "Labels");
        for (final Class<?> leaf : leaves(View.class)) {
            assertThat(served)
                    .as("the view %s has no method named for it", leaf.getName())
                    .containsKey(leaf);
            assertThat(IDL.methods())
                    .as("the method of %s is declared", leaf.getName())
                    .contains(served.get(leaf));
        }
    }

    @Test
    void everyExampleOfEveryCaseSurvivesTheWireAsJson() {
        // Harm: a value changes on its way through the JSON text, such as a decimal losing its
        // scale.
        for (final Codec codec : CODECS) {
            for (final Object example : codec.examples()) {
                final Object read = codec.read().apply(onTheWire(codec.write().apply(example)));
                assertThat(read)
                        .as("%s: %s written, sent and read", codec.declaration(), example)
                        .isEqualTo(example);
            }
        }
    }

    @Test
    void theKindsTheDescriptionDeclaresAreExactlyTheKindsWritten() {
        // Harm: the description names a case the Java types lack, or the code writes one it does
        // not name.
        for (final Codec codec : CODECS) {
            if (!IDL.names(codec.declaration()).contains("kind")
                    || IDL.member(codec.declaration(), "kind").enumNames().isEmpty()) {
                continue;
            }
            final Set<String> written = new LinkedHashSet<>();
            for (final Object example : codec.examples()) {
                written.add((String) struct(codec.write().apply(example)).get("kind"));
            }
            assertThat(written)
                    .as("the kinds of %s", codec.declaration())
                    .isEqualTo(IDL.member(codec.declaration(), "kind").enumNames());
        }
    }

    @Test
    void everyEnumerationOfTheDescriptionIsTheJavaConstantsByTheirWireNames() {
        // Harm: a constant is renamed on one side only and every value of it is refused at run
        // time.
        assertThat(IDL.member("type Author", "standing").enumNames())
                .as("an author's standing")
                .isEqualTo(wireNames(Author.Standing.class));
        assertThat(IDL.member("type Field", "kind").enumNames())
                .as("a field's kind")
                .isEqualTo(wireNames(Field.Kind.class));
        assertThat(IDL.member("type Schema", "capabilities").enumNames())
                .as("a schema's capabilities")
                .isEqualTo(wireNames(Capability.class));
        assertThat(IDL.member("type Issue", "closeReason").enumNames())
                .as("an issue's close reason")
                .isEqualTo(wireNames(CloseReason.class));
        assertThat(IDL.member("type Command", "reason").enumNames())
                .as("a close command's reason")
                .isEqualTo(wireNames(CloseReason.class));
        assertThat(IDL.member("in Issues", "related").enumNames())
                .as("what an issues read asks with")
                .isEqualTo(wireNames(Related.class));
        final Set<String> parts = new LinkedHashSet<>(wireNames(Part.Own.class));
        parts.add("boardField");
        assertThat(IDL.member("type Part", "kind").enumNames())
                .as("a part's kind")
                .isEqualTo(parts);
    }

    private static Set<String> wireNames(final Class<? extends Enum<?>> type) {
        return Arrays.stream(type.getEnumConstants())
                .map(IssuesWire::wire)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    @Test
    void noMemberIsWrittenThatTheDescriptionDoesNotDeclareAndTheRequiredOnesAreAlwaysThere() {
        // Harm: the wire carries a member nobody declared, or leaves out one a reader needs.
        for (final Codec codec : CODECS) {
            for (final Object example : codec.examples()) {
                final Map<String, Object> written = struct(codec.write().apply(example));
                assertThat(IDL.names(codec.declaration()))
                        .as("%s declares every member of %s", codec.declaration(), written)
                        .containsAll(written.keySet());
                if (!codec.variant()) {
                    assertThat(written.keySet())
                            .as("%s holds every required member", codec.declaration())
                            .containsAll(IDL.required(codec.declaration()));
                }
            }
        }
    }

    @Test
    void eachFailureIsTheErrorTheDescriptionDeclaresForItsCaseAndComesBackAsTheSameFailure() {
        // Harm: a failure of a read crosses the wire as an error nobody declared, or changes on the
        // way.
        for (final Failure failure : IssuesExamples.failures()) {
            final String name = IssuesWire.errorName(failure);
            final Map<String, Object> parameters = struct(IssuesWire.errorParameters(failure));
            assertThat(IDL.names("error " + name))
                    .as("the error %s declares what %s carries", name, failure)
                    .containsAll(parameters.keySet());
            assertThat(parameters.keySet())
                    .as("the error %s carries what it requires", name)
                    .containsAll(IDL.required("error " + name));
            assertThat(IssuesWire.failure(name, parameters))
                    .as("the failure %s as an error and back", failure)
                    .isEqualTo(failure);
        }
        assertThat(IssuesWire.failure("Failed", Map.of()))
                .as("an error that is none of the interface's failures")
                .isNull();
    }

    @Test
    void aWaitOfPartOfASecondIsRoundedUpSoNobodyAsksAgainTooEarly() {
        // Harm: a caller told to wait 0 seconds asks again at once and is limited again.
        final Failure failure = new Failure.RateLimited(Duration.ofMillis(1500), "Slow down");
        assertThat(
                        IssuesWire.failure(
                                IssuesWire.errorName(failure),
                                struct(IssuesWire.errorParameters(failure))))
                .as("one and a half seconds becomes two")
                .isEqualTo(new Failure.RateLimited(Duration.ofSeconds(2), "Slow down"));
    }

    @Test
    void anUnknownKindIsRefusedByEveryStructThatHasOne() {
        // Harm: an unknown case is read as some default and the caller acts on what was never said.
        for (final Codec codec : CODECS) {
            if (!codec.variant() || !IDL.names(codec.declaration()).contains("kind")) {
                continue;
            }
            for (final Object example : codec.examples()) {
                final Map<String, Object> written = struct(codec.write().apply(example));
                written.put("kind", "bogus");
                assertThatThrownBy(() -> codec.read().apply(written))
                        .as("%s of the kind bogus", codec.declaration())
                        .isInstanceOf(BuildReaderException.class)
                        .hasMessageContaining("bogus");
            }
        }
    }

    @Test
    void anUnknownConstantInAnyOtherEnumerationIsRefused() {
        // Harm: an unknown standing, close reason, capability or field kind is read as a default.
        final Map<String, Object> issue = struct(IssuesWire.issue(IssuesExamples.FULL));
        issue.put("closeReason", "bogus");
        assertThatThrownBy(() -> IssuesWire.issue(issue))
                .as("an issue's close reason")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("bogus");
        final Map<String, Object> standing = struct(IssuesWire.author(IssuesExamples.AUTHOR));
        standing.put("standing", "bogus");
        assertThatThrownBy(() -> IssuesWire.author(standing))
                .as("an author's standing")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("bogus");
        final Map<String, Object> schema = struct(IssuesWire.schema(IssuesExamples.SCHEMA));
        final List<Object> capabilities = new ArrayList<>((List<?>) schema.get("capabilities"));
        capabilities.add("bogus");
        schema.put("capabilities", capabilities);
        assertThatThrownBy(() -> IssuesWire.schema(schema))
                .as("a schema's capability")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("bogus");
        final Map<String, Object> kinds = struct(IssuesWire.schema(IssuesExamples.SCHEMA));
        final Map<String, Object> field = new LinkedHashMap<>(first(kinds.get("fields")));
        field.put("kind", "bogus");
        kinds.put("fields", List.of(field));
        assertThatThrownBy(() -> IssuesWire.schema(kinds))
                .as("a field's kind")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("bogus");
        final Map<String, Object> related = new LinkedHashMap<>();
        related.put("related", List.of("bogus"));
        assertThatThrownBy(() -> IssuesWire.related(related))
                .as("what an issues read asks with")
                .isInstanceOf(BuildReaderException.class)
                .hasMessageContaining("bogus");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> first(final Object list) {
        return (Map<String, Object>) ((List<?>) list).getFirst();
    }

    @Test
    void aRequiredMemberMissingFromAnExampleIsRefusedNeverANullPointer() {
        // Harm: a missing member reaches a record as null and surfaces far away as a
        // NullPointerException.
        final Map<String, Set<String>> optionalHere =
                Map.of(
                        "type Command", Set.of("parent", "value"),
                        "type Failure", Set.of("part"),
                        "type BatchResult", Set.of("command"));
        for (final Codec codec : CODECS) {
            for (final Object example : codec.examples()) {
                final Map<String, Object> written = struct(codec.write().apply(example));
                for (final String member : written.keySet()) {
                    final boolean optional =
                            codec.variant()
                                    ? optionalHere
                                                    .getOrDefault(codec.declaration(), Set.of())
                                                    .contains(member)
                                            || "createIssue".equals(written.get("kind"))
                                                    && "type".equals(member)
                                    : !IDL.required(codec.declaration()).contains(member);
                    if (optional) {
                        continue;
                    }
                    final Map<String, Object> without = new LinkedHashMap<>(written);
                    without.remove(member);
                    assertThatThrownBy(() -> codec.read().apply(without))
                            .as("%s without %s: %s", codec.declaration(), member, written)
                            .isInstanceOf(BuildReaderException.class);
                }
            }
        }
    }

    @Test
    void aMemberOfTheWrongShapeIsRefusedNeverANullPointer() {
        // Harm: a text where a list stands, or the reverse, is cast and fails with a
        // ClassCastException.
        final Map<String, Object> issue = struct(IssuesWire.issue(IssuesExamples.FULL));
        for (final String member : IDL.required("type Issue")) {
            final Map<String, Object> wrong = new LinkedHashMap<>(issue);
            wrong.put(member, issue.get(member) instanceof String ? List.of("x") : "x");
            assertThatThrownBy(() -> IssuesWire.issue(wrong))
                    .as("an issue with %s of the wrong shape", member)
                    .isInstanceOf(BuildReaderException.class);
            final Map<String, Object> nothing = new LinkedHashMap<>(issue);
            nothing.put(member, null);
            assertThatThrownBy(() -> IssuesWire.issue(nothing))
                    .as("an issue with %s null", member)
                    .isInstanceOf(BuildReaderException.class);
        }
        for (final Codec codec : CODECS) {
            for (final Object hostile :
                    Arrays.asList(null, "text", 5L, true, List.of(), new HashMap<>())) {
                assertThatThrownBy(() -> codec.read().apply(hostile))
                        .as("%s read from %s", codec.declaration(), hostile)
                        .isInstanceOf(BuildReaderException.class);
            }
        }
    }

    @Test
    void aValueTheTypeRefusesIsRefusedAsMalformedNotAsAnIllegalArgument() {
        // Harm: a blank reference or a rank expectation from the wire escapes as the record's own
        // exception.
        final Map<String, Object> issue = struct(IssuesWire.issue(IssuesExamples.FULL));
        issue.put("ref", "");
        assertThatThrownBy(() -> IssuesWire.issue(issue))
                .as("a blank issue reference")
                .isInstanceOf(BuildReaderException.class);
        issue.put("ref", "has a space");
        assertThatThrownBy(() -> IssuesWire.issue(issue))
                .as("a reference beyond the contract's characters")
                .isInstanceOf(BuildReaderException.class);
        final Map<String, Object> updated = struct(IssuesWire.issue(IssuesExamples.FULL));
        updated.put("updated", "yesterday");
        assertThatThrownBy(() -> IssuesWire.issue(updated))
                .as("a time that is none")
                .isInstanceOf(BuildReaderException.class);
        final Map<String, Object> number =
                struct(IssuesWire.fieldValue(new FieldValue.Number(java.math.BigDecimal.ONE)));
        number.put("value", "one");
        assertThatThrownBy(() -> IssuesWire.fieldValue(number))
                .as("a number that is none")
                .isInstanceOf(BuildReaderException.class);
        final Map<String, Object> batch = struct(IssuesWire.batch(IssuesExamples.batch("b1")));
        final Map<String, Object> rank = new LinkedHashMap<>(first(batch.get("expectations")));
        rank.put("parts", List.of(Map.of("kind", "rank")));
        batch.put("expectations", List.of(rank));
        assertThatThrownBy(() -> IssuesWire.batch(batch))
                .as("an expectation naming the rank")
                .isInstanceOf(BuildReaderException.class);
        batch.put("commands", List.of());
        assertThatThrownBy(() -> IssuesWire.batch(batch))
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
            assertThatThrownBy(() -> IssuesWire.issueId(id))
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
            assertThatThrownBy(() -> IssuesWire.command(assignees(members)))
                    .as("members of %s", members)
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void aPositionBeforeOrAfterNamingNoIssueIsRefused() {
        // Harm: a rank before nothing is carried out as a rank to the top.
        for (final String kind : List.of("before", "after")) {
            assertThatThrownBy(() -> IssuesWire.command(rank(Map.of("kind", kind))))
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
        assertThatThrownBy(() -> IssuesWire.command(create))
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
        assertThatThrownBy(() -> IssuesWire.issue(written))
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
                        odd.number(),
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
