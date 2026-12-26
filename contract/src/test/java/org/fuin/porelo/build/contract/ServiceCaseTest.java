package org.fuin.porelo.build.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;
import org.assertj.core.api.InstanceOfAssertFactories;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

class ServiceCaseTest {

    /**
     * Harm: a token added to a sign-in leaves for a forge before the person signed in, and hides an
     * adapter that wrongly needs one.
     */
    @Test
    void aSignInGetsNoTokenAndKeepsTheAddressItsCaseNames() throws Exception {
        final FakedInstance forge = FakedInstance.fresh();
        final List<ServiceCase> signIns =
                ServiceCase.all().stream().filter(each -> each.method().equals("SignIn")).toList();
        assertThat(signIns).as("the published sign-in cases").isNotEmpty();
        for (final ServiceCase signIn : signIns) {
            assertThat(signIn.call(forge))
                    .as("%s is sent as the case names it", signIn.name())
                    .isEqualTo(
                            ServiceCase.object(
                                    Json.parseExact(
                                            forge.substitute(Json.write(signIn.parameters())))))
                    .doesNotContainKey("token");
        }
    }

    /**
     * Harm: a case of one service runs, or is left out, by what an adapter serves of another, so an
     * untested function passes as tested.
     */
    @Test
    void aMethodOfTwoContractsNeedsTheFunctionOfItsOwn() throws Exception {
        assertThat(ServiceCase.function(HeldContracts.of("review"), "Comments", Map.of()))
                .as("a review's comments belong to reading it")
                .isEqualTo("read");
        assertThat(ServiceCase.function(HeldContracts.of("issues"), "Comments", Map.of()))
                .as("an issue's comments are a function of their own")
                .isEqualTo("comments");
    }

    /** Harm: a case kept for one forge alone never asks the adapter of a further one. */
    @Test
    void noPublishedCaseNamesAForge() throws Exception {
        final List<ServiceCase> cases = ServiceCase.all();
        assertThat(cases).as("the published service cases").isNotEmpty();
        assertThat(cases)
                .as("each case as every adapter is asked it")
                .allSatisfy(
                        each ->
                                assertThat(each.toString().toLowerCase(Locale.ROOT))
                                        .doesNotContain("github", "forgejo"));
    }

    /** Harm: a case left out of the list is never asked, and nothing says so. */
    @Test
    void everyCaseFolderIsListed() throws Exception {
        final Path folder =
                Path.of(
                                Objects.requireNonNull(
                                                ServiceCase.class.getResource(
                                                        "/org/fuin/porelo/build/contract/service/cases.json"))
                                        .toURI())
                        .resolveSibling("");
        try (Stream<Path> folders = Files.list(folder).filter(Files::isDirectory)) {
            assertThat(ServiceCase.all())
                    .extracting(ServiceCase::name)
                    .containsExactlyInAnyOrderElementsOf(
                            folders.map(each -> each.getFileName().toString()).toList());
        }
    }

    /** Harm: any refusal of a senseless address passes for the one the case is about. */
    @Test
    void aSentValueThatIsNoPathFailsTheCase() throws Exception {
        final ServiceCase refused = named("sign-in-refused");
        for (final String odd : List.of("", "api v3", "/api", "api/")) {
            assertThatThrownBy(() -> refused.with(ServiceValues.of(Map.of("api", odd))))
                    .as("the value '%s'", odd)
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("no path");
        }
    }

    /** Harm: a case that names no issue the tracker could have passes for the one it is about. */
    @Test
    void anIssueIsNamedInTheTrackersOwnFormAndNeverByNone() throws Exception {
        final ServiceCase comments = named("issues-comments-refused");
        for (final String name : List.of("app#1", "APP-1", "other/app#1")) {
            assertThat(
                            comments.with(ServiceValues.of(Map.of("board", "b/1", "issue", name)))
                                    .parameters())
                    .containsEntry("issue", name);
        }
        for (final String odd : List.of("", "app 1", "app@1")) {
            assertThatThrownBy(
                            () ->
                                    comments.with(
                                            ServiceValues.of(Map.of("board", "b/1", "issue", odd))))
                    .as("the name '%s'", odd)
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("no name");
        }
    }

    /**
     * Harm: a function the describe names but no case asks passes as tested, so an adapter ships it
     * broken.
     */
    @Test
    void aDescribedFunctionWithoutACaseIsNamed() throws Exception {
        final AdapterDescription declared =
                AdapterDescription.of(
                        "third",
                        List.of("https://<host>/"),
                        AdapterDescription.Service.of(
                                ForgeContracts.REVIEW, List.of("token"), "read", "merge"),
                        AdapterDescription.Service.of(
                                ForgeContracts.BUILD, List.of("token"), "read-status", "read-log"));
        assertThat(ServiceCase.uncovered(declared, ServiceCase.all()))
                .as("merge is described and no case asks it; the build cases ask the build's")
                .containsExactly("review merge");
        assertThat(
                        ServiceCase.uncovered(
                                declared,
                                ServiceCase.all().stream()
                                        .filter(each -> !each.function().equals("read"))
                                        .toList()))
                .as("a function whose last case is gone")
                .containsExactly("review read", "review merge");
    }

    /**
     * Harm: a further forge's test leaves a value out, or keeps one for a case that no longer asks
     * it, and the case then holds the adapter to something else than it reads.
     */
    @Test
    void aValueMissingOrNotAskedForFailsTheCase() throws Exception {
        final ServiceCase refused = named("sign-in-refused");
        assertThatThrownBy(() -> refused.with(ServiceValues.NONE))
                .as("the case names {{api}}")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("[api]");
        assertThatThrownBy(
                        () -> refused.with(ServiceValues.of(Map.of("api", "api/v9", "pulls", "p"))))
                .as("the case names no {{pulls}}")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("[api, pulls]");
        assertThat(refused.with(ServiceValues.of(Map.of("api", "api/v9"))).parameters())
                .as("the value stands in the question")
                .containsEntry("api", "{{web}}/api/v9/");
    }

    /**
     * Harm: the adapter of a further forge passes the suite although its test never said what its
     * forge decides.
     */
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "starts its stand-in by a shell script")
    @Test
    void aThirdAdapterWithoutValuesFailsTheCasesThatAskForThem() throws Exception {
        final AdapterContract third =
                new AdapterContract(ServiceCaseTest.class, "third") {
                    @Override
                    protected AdapterDescription declared() {
                        return AdapterDescription.of(
                                "third",
                                List.of("https://<host>/"),
                                AdapterDescription.Service.of(
                                        ForgeContracts.REVIEW, List.of("token"), "sign-in"));
                    }

                    @Override
                    protected Object expectedBuildAnswer(final String name) {
                        throw new IllegalStateException("no build case is asked here");
                    }

                    @Override
                    protected ServiceValues serviceValues(final String name) {
                        return ServiceValues.NONE;
                    }
                };
        final List<DynamicTest> tests = third.everyAdapterAnswersTheServiceContracts().toList();
        assertThat(tests)
                .as("the cases of the one described function")
                .extracting(DynamicTest::getDisplayName)
                .containsExactlyInAnyOrder("sign-in", "sign-in-no-client", "sign-in-refused");
        for (final DynamicTest test : tests) {
            assertThatThrownBy(() -> test.getExecutable().execute())
                    .as("%s without its values", test.getDisplayName())
                    .isInstanceOf(AssertionError.class)
                    .hasMessageContaining("the adapter's test");
        }
    }

    /** Harm: a value that is a placeholder of the suite's makes any answer pass. */
    @Test
    void aValueThatIsAPlaceholderItselfFailsTheCase() throws Exception {
        final ServiceCase refused = named("sign-in-refused");
        assertThatThrownBy(() -> refused.with(ServiceValues.of(Map.of("api", "{{message}}"))))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("placeholder");
    }

    /** Harm: an adapter is held to another forge's outcome, or to none. */
    @Test
    void aCaseOfSeveralOutcomesHoldsTheOneTheTestNames() throws Exception {
        final ServiceCase signing = named("keys-signing");
        assertThatThrownBy(() -> signing.with(ServiceValues.NONE))
                .as("no outcome named")
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> signing.with(ServiceValues.NONE.outcome("guessed")))
                .as("an outcome the case does not list")
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> named("keys").with(ServiceValues.NONE.outcome("answered")))
                .as("an outcome named for a case that has one alone")
                .isInstanceOf(AssertionError.class);
        assertThat(signing.with(ServiceValues.NONE.outcome("unsupported")).expected().error())
                .isEqualTo("NotSupported");
    }

    /** Harm: a forge whose tracker takes other lengths cannot be held to the suite at all. */
    @Test
    void aValueMayBeAListOrAnObjectWhereItsPlaceholderStandsAlone() throws Exception {
        final Map<String, Object> values =
                Map.of(
                        "board",
                        "boards/1",
                        "capabilities",
                        List.of("rank"),
                        "limits",
                        Map.of("title", 80),
                        "defaultLabels",
                        List.of());
        final Object schema =
                named("issues-schema")
                        .with(ServiceValues.of(values).outcome("no-priority"))
                        .expected()
                        .fields()
                        .get("schema");
        assertThat(schema)
                .asInstanceOf(InstanceOfAssertFactories.MAP)
                .containsEntry("capabilities", List.of("rank"))
                .extractingByKey("limits", InstanceOfAssertFactories.MAP)
                .extractingByKey("title")
                .as("a number as the suite reads an answer's")
                .isEqualTo(Json.parseExact("80"));
        assertThatThrownBy(
                        () ->
                                named("issues-schema")
                                        .with(
                                                ServiceValues.of(
                                                                with(
                                                                        values,
                                                                        "capabilities",
                                                                        List.of("{{opaque}}")))
                                                        .outcome("no-priority")))
                .as("a placeholder within a list")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("placeholder");
        assertThatThrownBy(
                        () ->
                                named("issues-schema")
                                        .with(
                                                ServiceValues.of(with(values, "board", 1))
                                                        .outcome("no-priority")))
                .as("a number as part of a text")
                .isInstanceOf(AssertionError.class);
    }

    /** Harm: an adapter that says it looked first sends the write all the same and passes. */
    @Test
    void anOutcomeReachedBeforeAnyWriteAllowsNone() throws Exception {
        final ServiceCase unknown = named("reply-unknown-thread");
        final ServiceValues pulls = ServiceValues.of(Map.of("pulls", "pull"));
        assertThat(unknown.with(pulls.outcome("sent")).writes())
                .containsExactly("reply 101: Done.");
        assertThat(unknown.with(pulls.outcome("looked-up")).writes()).isEmpty();
    }

    private static Map<String, Object> with(
            final Map<String, Object> values, final String name, final Object value) {
        final Map<String, Object> changed = new HashMap<>(values);
        changed.put(name, value);
        return changed;
    }

    private static ServiceCase named(final String name) throws Exception {
        return ServiceCase.all().stream()
                .filter(each -> each.name().equals(name))
                .findFirst()
                .orElseThrow();
    }
}
