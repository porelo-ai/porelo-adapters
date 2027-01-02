package org.fuin.porelo.adapters.architecture;

import static com.tngtech.archunit.base.DescribedPredicate.not;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.assertj.core.api.SoftAssertions;
import org.fuin.porelo.build.review.PlantedReach;
import org.fuin.porelo.planted.Unlisted;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.SAXException;

/**
 * Each module with main code uses only its own Porelo packages and those of the Porelo modules its
 * pom declares directly, test and provided scope left out. Harm: a class that reaches a Porelo
 * module only through another dependency, or one the module may not use at all, such as Porelo's
 * core from an adapter. Every package outside {@code org.fuin.porelo} is free.
 */
class ModuleRelationsTest {

    private static final String PORELO = "org.fuin.porelo";

    /**
     * The packages of each Porelo artifact the modules may name. This repository's own modules own
     * their subpackages; another repository's packages are named exactly, since a test artifact
     * there nests its package below them ({@code org.fuin.porelo.forge.github.fake}).
     */
    private static final Map<String, List<String>> PACKAGES =
            Map.ofEntries(
                    Map.entry("porelo-agent-wire", List.of(PORELO + ".agent.wire..")),
                    Map.entry("porelo-simulated-model", List.of(PORELO + ".simulated.model..")),
                    Map.entry("porelo-build-contract", List.of(PORELO + ".build.contract..")),
                    Map.entry("porelo-issues-api", List.of(PORELO + ".issues.api..")),
                    Map.entry("porelo-adapter-http", List.of(PORELO + ".build.http..")),
                    Map.entry("porelo-adapter-review", List.of(PORELO + ".build.review..")),
                    Map.entry("porelo-adapter-github", List.of(PORELO + ".build.github..")),
                    Map.entry("porelo-adapter-forgejo", List.of(PORELO + ".build.forgejo..")),
                    Map.entry(
                            "porelo-build-api",
                            List.of(PORELO + ".build.api", PORELO + ".build.api.review")),
                    Map.entry("porelo-wire", List.of(PORELO + ".wire")),
                    Map.entry("porelo-wire-adapter", List.of(PORELO + ".wire.adapter")),
                    Map.entry("porelo-agent-api", List.of(PORELO + ".agent.api")),
                    Map.entry("porelo-contracts-base", List.of(PORELO + ".contracts.base")),
                    Map.entry("porelo-contracts-http", List.of(PORELO + ".contracts.http")),
                    Map.entry(
                            "porelo-contracts-adapter",
                            List.of(
                                    PORELO + ".contracts.adapter.adapter",
                                    PORELO + ".contracts.adapter.admin",
                                    PORELO + ".contracts.adapter.agent",
                                    PORELO + ".contracts.adapter.build",
                                    PORELO + ".contracts.adapter.common",
                                    PORELO + ".contracts.adapter.directory",
                                    PORELO + ".contracts.adapter.ecosystem",
                                    PORELO + ".contracts.adapter.issues",
                                    PORELO + ".contracts.adapter.review")),
                    Map.entry("porelo-forge-http", List.of(PORELO + ".forge.http")),
                    Map.entry("porelo-telemetry", List.of(PORELO + ".telemetry")),
                    Map.entry("porelo-forge-client-common", List.of(PORELO + ".forge.common")),
                    Map.entry(
                            "porelo-forge-client-github",
                            List.of(PORELO + ".forge.github", PORELO + ".forge.github.model")),
                    Map.entry(
                            "porelo-forge-client-forgejo",
                            List.of(PORELO + ".forge.forgejo", PORELO + ".forge.forgejo.model")));

    /** A module with main code: its directory, its artifact and the Porelo artifacts it may use. */
    record Module(String directory, String artifact, Set<String> uses) {

        String[] allowedPackages() {
            return Stream.concat(Stream.of(artifact), uses.stream())
                    .flatMap(name -> packagesOf(name).stream())
                    .toArray(String[]::new);
        }

        @Override
        public String toString() {
            return directory;
        }
    }

    static Stream<Module> modules() {
        return Stream.of(
                new Module(
                        "agent-wire",
                        "porelo-agent-wire",
                        Set.of("porelo-agent-api", "porelo-contracts-base")),
                new Module("simulated-model", "porelo-simulated-model", Set.of()),
                new Module(
                        "contract",
                        "porelo-build-contract",
                        Set.of(
                                "porelo-build-api",
                                "porelo-wire",
                                "porelo-wire-adapter",
                                "porelo-contracts-base",
                                "porelo-contracts-http",
                                "porelo-contracts-adapter")),
                new Module(
                        "issues-api",
                        "porelo-issues-api",
                        Set.of(
                                "porelo-build-api",
                                "porelo-wire",
                                "porelo-wire-adapter",
                                "porelo-contracts-base",
                                "porelo-contracts-http",
                                "porelo-contracts-adapter")),
                new Module(
                        "adapters/http",
                        "porelo-adapter-http",
                        Set.of(
                                "porelo-build-api",
                                "porelo-wire",
                                "porelo-wire-adapter",
                                "porelo-contracts-http",
                                "porelo-forge-http",
                                "porelo-telemetry")),
                new Module("adapters/review", "porelo-adapter-review", Set.of("porelo-build-api")),
                new Module(
                        "adapters/github",
                        "porelo-adapter-github",
                        Set.of(
                                "porelo-issues-api",
                                "porelo-adapter-http",
                                "porelo-build-api",
                                "porelo-wire",
                                "porelo-wire-adapter",
                                "porelo-contracts-base",
                                "porelo-contracts-adapter",
                                "porelo-adapter-review",
                                "porelo-forge-http",
                                "porelo-telemetry",
                                "porelo-forge-client-common",
                                "porelo-forge-client-github")),
                new Module(
                        "adapters/forgejo",
                        "porelo-adapter-forgejo",
                        Set.of(
                                "porelo-adapter-http",
                                "porelo-build-api",
                                "porelo-wire",
                                "porelo-wire-adapter",
                                "porelo-contracts-base",
                                "porelo-adapter-review",
                                "porelo-forge-http",
                                "porelo-telemetry",
                                "porelo-forge-client-common",
                                "porelo-forge-client-forgejo")));
    }

    private static Path root;

    private static JavaClasses porelo;

    @BeforeAll
    static void importClasses() {
        final String named = System.getProperty("porelo.adapters.root");
        assertThat(named).as("the repository's directory, set by this module's pom").isNotBlank();
        root = Path.of(named);
        porelo = imported();
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modules")
    void usesOnlyThePoreloPackagesItsPomDeclares(final Module module) throws IOException {
        final JavaClasses classes = mainClasses(location(module));
        assertThat(classes).as("the main classes of %s", module).isNotEmpty();

        rule(module).check(classes);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modules")
    void listsExactlyThePoreloModulesItsPomDeclares(final Module module) throws Exception {
        final Path pom = root.resolve(module.directory()).resolve("pom.xml");
        assertThat(text(project(pom), "artifactId"))
                .as("the artifact %s/pom.xml builds", module)
                .isEqualTo(module.artifact());
        assertThat(declared(pom))
                .as(
                        "the Porelo artifacts %s/pom.xml and its parents declare outside test and"
                                + " provided scope",
                        module)
                .isEqualTo(new TreeSet<>(module.uses()));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("modules")
    void theImportHoldsTheModuleAndEveryListedPackage(final Module module) {
        final SoftAssertions softly = new SoftAssertions();
        for (final String pkg : module.allowedPackages()) {
            softly.assertThat(porelo.stream().anyMatch(resideInAPackage(pkg)::test))
                    .as("the import for %s holds classes of %s", module, pkg)
                    .isTrue();
        }
        softly.assertAll();
    }

    /**
     * Harm: Porelo moves a package into another artifact, the map keeps naming the old one, and a
     * module's pom names the artifact the package left while it compiles through another one.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("otherArtifacts")
    void theJarOfAnotherRepositorysArtifactHoldsThePackagesNamedForIt(final String artifact)
            throws IOException {
        final Set<String> held;
        try (JarFile jar = new JarFile(jarOf(artifact).toFile())) {
            held =
                    jar.stream()
                            .map(entry -> entry.getName())
                            .filter(name -> name.endsWith(".class") && name.contains("/"))
                            .map(name -> name.substring(0, name.lastIndexOf('/')).replace('/', '.'))
                            .collect(Collectors.toCollection(TreeSet::new));
        }

        assertThat(held)
                .as("the packages with classes in the jar of %s", artifact)
                .containsAll(packagesOf(artifact));
    }

    @Test
    void aClassThatReachesAnUnlistedPackageBreaksTheRule() {
        final Module review =
                modules()
                        .filter(module -> module.directory().equals("adapters/review"))
                        .findFirst()
                        .orElseThrow();
        final JavaClasses planted = imported(PlantedReach.class, Unlisted.class);

        assertThatThrownBy(() -> rule(review).check(planted))
                .as("the review module's rule with a planted class reaching unlisted packages")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(PlantedReach.class.getName())
                .hasMessageContaining(Unlisted.class.getName())
                .hasMessageContaining(PORELO + ".wire.");
    }

    @Test
    void everyModuleWithMainCodeIsListed() throws IOException {
        final Set<String> withMainCode;
        try (Stream<Path> paths = Files.walk(root)) {
            withMainCode =
                    paths.filter(path -> path.endsWith(Path.of("src", "main", "java")))
                            .map(path -> root.relativize(path.getParent().getParent().getParent()))
                            .filter(directory -> !directory.toString().isEmpty())
                            .filter(directory -> !hasSegment(directory, "target"))
                            .map(ModuleRelationsTest::slashed)
                            .collect(Collectors.toCollection(TreeSet::new));
        }
        final Set<String> listed =
                modules().map(Module::directory).collect(Collectors.toCollection(TreeSet::new));

        assertThat(withMainCode)
                .as("the directories holding src/main/java, each held to its packages here")
                .isEqualTo(listed);
    }

    /** The artifacts of the map that another repository publishes. */
    static Stream<String> otherArtifacts() {
        final Set<String> own = modules().map(Module::artifact).collect(Collectors.toSet());
        return PACKAGES.keySet().stream().filter(artifact -> !own.contains(artifact)).sorted();
    }

    /** The one jar of the artifact on this test's class path, its test jar left out. */
    private static Path jarOf(final String artifact) {
        final Pattern named = Pattern.compile(Pattern.quote(artifact) + "-\\d[^/]*\\.jar");
        final List<Path> found = new ArrayList<>();
        for (final String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            final Path path = Path.of(entry);
            final String name = path.getFileName().toString();
            if (named.matcher(name).matches() && !name.endsWith("-tests.jar")) {
                found.add(path);
            }
        }
        assertThat(found).as("the class path entries of %s", artifact).hasSize(1);
        return found.getFirst();
    }

    private static List<String> packagesOf(final String artifact) {
        return Objects.requireNonNull(
                PACKAGES.get(artifact), () -> "no packages named for the artifact " + artifact);
    }

    /** Every class of the module is judged, whatever its package. */
    private static ArchRule rule(final Module module) {
        return noClasses()
                .should()
                .dependOnClassesThat(
                        resideInAPackage(PORELO + "..")
                                .and(not(resideInAnyPackage(module.allowedPackages()))))
                .because(module + " may use only the Porelo modules its pom declares");
    }

    /** The module's main classes on this test's class path: its classes directory or its jar. */
    private static Path location(final Module module) {
        final List<Path> found = new ArrayList<>();
        for (final String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            final Path path = Path.of(entry);
            final String name = path.getFileName().toString();
            if (path.endsWith(Path.of(module.directory(), "target", "classes"))
                    || name.startsWith(module.artifact() + "-")
                            && name.endsWith(".jar")
                            && !name.endsWith("-tests.jar")) {
                found.add(path);
            }
        }
        assertThat(found).as("the class path entries of %s", module).hasSize(1);
        return found.getFirst();
    }

    /** A test phase puts a module's classes directory on the class path, a verify its jar. */
    private static JavaClasses mainClasses(final Path location) throws IOException {
        if (Files.isDirectory(location)) {
            return new ClassFileImporter().importPath(location);
        }
        try (JarFile jar = new JarFile(location.toFile())) {
            return new ClassFileImporter().importJar(jar);
        }
    }

    /** The main classes below {@code org.fuin.porelo}, and the planted test classes named. */
    private static JavaClasses imported(final Class<?>... planted) {
        final List<String> files =
                Stream.of(planted)
                        .map(type -> type.getName().replace('.', '/') + ".class")
                        .toList();
        return new ClassFileImporter()
                .withImportOption(
                        location ->
                                ImportOption.Predefined.DO_NOT_INCLUDE_TESTS.includes(location)
                                        || files.stream().anyMatch(location::contains))
                .importPackages(PORELO);
    }

    /**
     * The Porelo artifacts a pom and the poms of its directory's parents up to the repository's
     * declare outside test and provided scope, in their own and their profiles' dependencies.
     */
    private static Set<String> declared(final Path pom)
            throws IOException, ParserConfigurationException, SAXException {
        final Set<String> found = new TreeSet<>();
        for (Path directory = pom.getParent();
                directory.startsWith(root);
                directory = directory.getParent()) {
            final Element project = project(directory.resolve("pom.xml"));
            final List<Element> lists = new ArrayList<>(children(project, "dependencies"));
            for (final Element profiles : children(project, "profiles")) {
                for (final Element profile : children(profiles, "profile")) {
                    lists.addAll(children(profile, "dependencies"));
                }
            }
            for (final Element dependencies : lists) {
                for (final Element dependency : children(dependencies, "dependency")) {
                    if (isPorelo(text(dependency, "groupId"))
                            && !Set.of("test", "provided").contains(text(dependency, "scope"))) {
                        found.add(text(dependency, "artifactId"));
                    }
                }
            }
        }
        return found;
    }

    /** A group written as any other property is refused, since its value cannot be read here. */
    private static boolean isPorelo(final String group) {
        if (group.contains("${") && !group.equals("${project.groupId}")) {
            throw new IllegalStateException(
                    "a dependency's groupId this test cannot read: " + group);
        }
        return group.equals(PORELO) || group.equals("${project.groupId}");
    }

    private static Element project(final Path pom)
            throws IOException, ParserConfigurationException, SAXException {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        try (InputStream in = Files.newInputStream(pom)) {
            return factory.newDocumentBuilder().parse(in).getDocumentElement();
        }
    }

    private static boolean hasSegment(final Path path, final String segment) {
        for (final Path part : path) {
            if (part.toString().equals(segment)) {
                return true;
            }
        }
        return false;
    }

    private static String slashed(final Path path) {
        final List<String> parts = new ArrayList<>();
        path.forEach(part -> parts.add(part.toString()));
        return String.join("/", parts);
    }

    private static List<Element> children(final Element parent, final String name) {
        final List<Element> found = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && element.getTagName().equals(name)) {
                found.add(element);
            }
        }
        return found;
    }

    private static String text(final Element parent, final String name) {
        final List<Element> found = children(parent, name);
        return found.isEmpty() ? "" : found.getFirst().getTextContent().strip();
    }
}
