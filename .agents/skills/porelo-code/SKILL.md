---
name: porelo-code
description: Porelo rules for code and builds: downloads, input, comments, dot files, Maven, modules, READMEs, publishing, parent pom, NullAway, Javadoc, pins, snapshots, native images, licenses. Use when changing code, a pom, a workflow or a release.
---

> **BEGIN Shared Skill porelo-code** · sha256 `7713177305da542f` · changed 2026-12-26T07:53Z

# porelo-code

## Security and tools

- **Every download follows redirects (`curl -L`), since any server may answer with one, and is
  checked against the digest its source names before it is used.** Credentials are never passed on
  to another host (`--location-trusted` is never used).
- **Every outside fetch in a build, a test or a release goes through the shared mechanisms, never its own `curl`,
  `apt-get`, `dnf`, `docker pull` or `podman pull`**: `pinned_fetch` and `pinned_retry`, `porelo-packages`,
  `porelo-image` and the wrapper script of the folder `porelo-fetch`. Each has a time limit per attempt, a bounded
  number of attempts and a cache, a second source or both; a fetch that can have neither is named in `downloads.yml`
  with its reason. Maven's and Gradle's registries have GitHub's cache alone. A fallback is permanent, never taken
  out once the first source answers again. `downloads.yml` names every outside host, and
  `porelo-release check-fetches` refuses a bare fetch or a `downloads.yml` that does not hold.
- **Input from outside - upstream metadata, the environment, a file or an answer from another
  program - is validated before it reaches a file, a command or a decision.**
- **A binary run with more rights than its caller is taken by path and refused when it or its
  directory could have been placed or changed by anybody else.**
- **A long build or suite is watched through `tee` into a file**, never through a pipe into `grep`,
  which holds everything back until the end and looks like a hang.

## Code and builds

- **A comment says why, never what, in one line where it can.** Reasoning that does not fit goes into
  documentation or a decision, and a small named method is preferred over a comment explaining a
  block.
- **Every time limit follows one of four factors of the configuration, each 1.0 by default**:
  `limits.services` (an answer from outside: a forge, an API, a download, a homeserver, another Porelo
  program), `limits.machines` (a program, container or machine starting, stopping or running a command),
  `limits.polling` (how often something is looked at again) and `limits.retries` (how often, and after what
  pause, a failed step is tried again). The constant stays as the default and is multiplied by its group's
  factor, so a slow network or machine is met by one setting, not by a new build. A limit is a named
  setting of its own only where it is a real decision of the person, such as a card's or token's life, how
  long rows are kept or an agent's run limit. Sizes and counts, internal pacing, protocol values and the
  build and rental tools' limits stay fixed; a size limit a real project can reach is removed, not made
  settable. Putting a constant under its factor is at most size S.
- **Dot files are not committed.** `.gitignore` ignores `.*` and excepts only what a build, the
  shared code style or the agents' rules need - `.github`, `.gitignore`, `.gitkeep`, `.editorconfig`,
  `.git-blame-ignore-revs`, `.agents`, and `.claude/skills` alone of `.claude` (`!.claude`, `.claude/*`,
  `!.claude/skills`), in a Maven repository also `.mvn` - and what is true of one machine goes into
  `.AGENTS.md` or a local skill.
- **Maven is the build system: a Java repository builds, checks and tests with Java and Maven only.**
  Another build tool only where the platform a repository builds for supports no other - an IntelliJ
  plugin, since JetBrains supports only Gradle - named with the reason in its repository's own part. A
  file that cannot be Java - `mvnw`, or a script that runs where there is no Java yet - is named in its
  repository's own part with the reason, and no repository keeps a copy of a helper another one has.
  There are two exceptions. One is the folder `.github/actions/porelo-fetch`, the shared scripts and mirror lists a
  build fetches with, which a repository copies whole and unchanged from porelo-buildtools, since those steps run
  before there is Java; `check-shared` refuses a copy that differs. The other is porelo-planner's native
  executable, which a CI step downloads from Artifactory, pinned by version and sha256, and runs to check
  the repository's issues and stories: a pinned download, never a copy kept in it. Commits are checked by
  porelo-release's `check-commits`.
- **Maven modules that belong together - the layers of one program, its packages - are submodules of
  one module of packaging `pom` named for what they share**, so the root lists parts, not pieces.
  Grouping changes only `parent` and `relativePath`, never a `groupId` or `artifactId`.
- **Every directory with a `pom.xml` has a `README.md`**: two or three sentences on what the module is
  and is not, a link to each of its submodules, and only the few technical facts that matter most, such
  as what it must never depend on; details are linked in `doc/`, never repeated. `porelo-release
  check-readmes` holds it. The repository's root `README.md` is a landing page and follows porelo-writing's
  order for one, kept short.
- **Only what another repository or an outsider builds against is published to Maven Central, each such
  module opting in; the root and every grouping module are never published.** Every published pom is
  flattened, so it names no parent and a consumer needs nothing but the module itself; `porelo-release
  check-releases` refuses a release whose published pom still names one. A BOM is imported, never a
  parent.
- **Every Porelo Maven repository takes `org.fuin.porelo:porelo-parent` as its parent** and declares only what
  is its own; one that publishes declares `flatten-maven-plugin` by name in its root, and the parent's
  management flattens every module. `porelo-parent` names no parent; its own build uses nothing of another
  Porelo repository, and it pins `porelo-machines` and `porelo-release` for its children, which their workflows
  run through its `ci-tools` profile.
- **Every Java package with main code is `@NullMarked` and checked by NullAway as an error when it
  compiles**, with a test that fails on an unmarked package.
- **`Files.move` with `ATOMIC_MOVE` replaces a file that already has the target name**; where the
  first of two writers must win, publish with `Files.createLink` (`link(2)`), which fails on an
  existing name.
- **Java code carries brief Javadoc on every public type and method; a test method's name reads as a
  sentence (never `testXxx`) and an assertion states its reason (`.as(...)`).** Every build call in
  CI names its repositories in the repository itself (Maven: `-s settings.xml`).
- **Everything a build runs is pinned**: actions by commit with the version beside it, the JDK (from
  `porelo-machines jdk --github`), the build tool's wrapper (Maven, Gradle) and images by version and
  digest. `porelo-release check-actions` enforces it. Dependabot moves only the actions, weekly, in one
  group, after three days; the operator merges each, as code owner of `.github/`, once the pull
  request's light check (no rented machine) passes. Everything else is moved by the repository's agent.
- **While it is developed, a repository may build against another Porelo repository's snapshot from
  Sonatype**, and its build may fail for a while when that snapshot moves; a release depends only on
  releases, which the release build checks. A release publishes dependencies before their consumers
  and pins released dependencies before releasing a consumer. Hand over each repository's release
  commit, operator-created tag, and next-snapshot commit for one push.
- **Packages are built online**: offline, the CycloneDX bill of materials skips itself with only a
  warning, and the package ships without it.
- **A publish is believed only once the published index shows the exact version**, probed with
  retries; a snapshot version sorts above the one before it. Retiring a package removes it from the
  index too.
- **Every native executable is built for its architecture's baseline**, `-march=x86-64` on x86-64 and
  `-march=armv8-a` on arm64, so it starts on any CPU of that architecture, and the build checks each
  executable for exactly that instruction set.
- **A shell function never changes `errexit` when its caller must handle a nonzero return.** Capture
  expected failures explicitly, preserve command status through pipelines, and report unexpected
  failures with their line and exit code.
- **Maven Central deployments are published manually by the operator in the Sonatype portal, with
  automatic publication disabled.** A green release run is reported as waiting for that publication.
- **Small changes stay on snapshots, and a release gathers changes worth publishing together.**
- **A new Java library uses `LGPL-3.0-or-later`; an API that others build their own extensions
  against (such as an adapter's or a plugin's interface library) uses `Apache-2.0`.** Keep existing
  product licenses unless a license change is explicitly agreed.
- **An ecosystem adapter or build-tool plugin only helps a project start**: it is judged by whether its
  answer matches the real build, secures nothing, and once `project.yml` exists Porelo never watches,
  compares or updates what stands in it.
- **A measurement of a library or an approach is a small throwaway project of about five minutes**,
  holding only the planned classes, never a slice of the real repository.

## Snapshots

- **A dependency between Porelo repositories may be pinned to a snapshot, and whatever a snapshot needs of another
  Porelo repository is a snapshot too.** A pin to a release only, where the dependency moves on main, is a bug -
  Highest when it blocks a live test; publishing a snapshot is preferred over cutting a release.

## Secrets and issue numbers in code

- **A secret never appears in a command line, a log line, a file name or an answer.** It reaches a
  process through its environment or standard input, is stored only encrypted and readable by its
  owner, never touches a filesystem in CI, and is never promised to be wiped from memory in Java or
  Dart - only kept in fewer copies for less time.
- **Code, comments, test names and anything that ships never cite an issue number**; they state the
  constraint itself, since the issue is deleted once it is finished.

## Failing

- **Fail closed and loud**: when a dependency is unreachable, a key is unknown or a check cannot run,
  stop with a non-zero exit code and say why; inside a program, an exception that says why does the
  same. Never silently do less.
- **An outside service's own answer is never swallowed**: when a call to GitHub, a registry, a provider or any
  other service fails, the log line and the error a person sees carry what the service said - its status, its
  error code and message, and a retry-after it gave - beside the program's own words, with secrets left out. A
  wrapping exception keeps the original as its cause, and every layer that logs or answers passes it on; "request
  failed" without the service's words is a bug. This holds for the code that ships; a test or helper script follows
  it where that helps the person reading its failure.

## Shell scripts

- **A change to a shell script runs `./mvnw spotless:check` before Push ready** in every repository whose build
  checks shell scripts with shfmt through spotless, as `porelo-parent` does; CI fails on it.

## Package relations

- **Every Java module that depends on a Porelo artifact has one ArchUnit rule that holds it to the Porelo packages of
  the modules its `pom.xml` declares directly**, test and provided scope left out. A package outside
  `org.fuin.porelo` is free; a Porelo package that only reaches the module through another dependency is refused, so
  each used module is declared. A repository that uses nothing of Porelo writes no rule, and neither does
  `porelo-buildtools`, whose modules use only each other and serve every repository's build.
- **The rule names its allowed packages in an explicit map, artifact to package**, beside the module's own
  packages, and a second test checks that the map's artifacts equal the pom's direct non-test Porelo dependencies, so
  neither drifts from the other: a dependency added to the pom fails until its packages are named, and one named
  without being declared fails too.
- **A package that nests another module's package is named exactly, never with `..`**: `org.fuin.porelo.organization`,
  `org.fuin.porelo.app` and `org.fuin.porelo.planner.store` are parents of other modules' packages, and a prefix would
  allow all of them. Packages stand for modules, not for repositories: porelo-adapters shares
  `org.fuin.porelo.build` and `org.fuin.porelo.agent` with porelo, so no rule names a repository by prefix.
- **The rule reads main classes only** (`ImportOption.Predefined.DO_NOT_INCLUDE_TESTS`), since test code shares
  packages across modules, and it reads bytecode, so a fully qualified name without an import is seen; a constant
  that javac inlines is not, which is the only use a rule cannot see.
- **The rule runs where the classes it judges are on the test class path**: in the module itself, or in a module that
  declares every judged module in test scope (porelo's `architecture-tests`). ArchUnit judges only the classes it
  imports; a rule elsewhere finds nothing and passes.
- **A planted test class that breaks the rule is seen to fail first**, and a test checks that the import holds classes
  of the module and of every listed package: an empty import, or a package renamed away, passes silently otherwise.
- **The rule is held in each module's own test code, from the example below**: its class name, the map and the own
  package are the only lines that differ. ArchUnit comes in test scope without a version, as porelo-parent manages it.

```java
package org.fuin.porelo.agent.impl.example;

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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.fuin.porelo.planted.Unlisted;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Holds this module to the Porelo packages of the modules its pom declares directly. Harm: a class
 * that reaches a Porelo module only through another dependency, or one the module may not use.
 */
class PackageRelationsTest {

    /** This module's own packages. */
    private static final String OWN = "org.fuin.porelo.agent.impl.example..";

    /**
     * Each Porelo artifact the pom declares outside test scope, with its packages, nested ones
     * exact.
     */
    private static final Map<String, String> ALLOWED =
            Map.of(
                    "porelo-agent-api", "org.fuin.porelo.agent.api",
                    "porelo-agent-support", "org.fuin.porelo.agent.support",
                    "porelo-agent-wire", "org.fuin.porelo.agent.wire",
                    "porelo-wire", "org.fuin.porelo.wire..");

    @Test
    void usesOnlyThePackagesOfWhatItsPomDeclares() {
        rule().check(imported());
    }

    @Test
    void theListIsThePomsDirectPoreloDependencies() throws Exception {
        assertThat(declared(Path.of("pom.xml")))
                .as("the Porelo artifacts pom.xml declares outside test scope")
                .isEqualTo(new TreeSet<>(ALLOWED.keySet()));
    }

    @Test
    void theImportHoldsThisModuleAndEveryListedPackage() {
        final JavaClasses classes = imported();
        Stream.concat(Stream.of(OWN), ALLOWED.values().stream())
                .forEach(
                        pkg ->
                                assertThat(classes.stream().anyMatch(resideInAPackage(pkg)::test))
                                        .as("the import holds classes of %s", pkg)
                                        .isTrue());
    }

    @Test
    void aClassThatReachesAnUnlistedPackageBreaksTheRule() {
        assertThatThrownBy(() -> rule().check(imported(PlantedReach.class, Unlisted.class)))
                .as("the rule with a planted class that uses a package no module lists")
                .hasMessageContaining(PlantedReach.class.getName());
    }

    private static ArchRule rule() {
        final List<String> allowed = new ArrayList<>(ALLOWED.values());
        allowed.add(OWN);
        return noClasses()
                .that()
                .resideInAPackage(OWN)
                .should()
                .dependOnClassesThat(
                        resideInAPackage("org.fuin.porelo..")
                                .and(not(resideInAnyPackage(allowed.toArray(String[]::new)))))
                .because("a module uses only the Porelo packages of the modules its pom declares");
    }

    /** The main classes, and the planted test classes named. */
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
                .importPackages("org.fuin.porelo");
    }

    /**
     * The Porelo artifacts a pom's own {@code dependencies} name outside test and provided scope.
     */
    static Set<String> declared(final Path pom) throws Exception {
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        final Element project =
                factory.newDocumentBuilder().parse(pom.toFile()).getDocumentElement();
        final Set<String> found = new TreeSet<>();
        for (final Element dependencies : children(project, "dependencies")) {
            for (final Element dependency : children(dependencies, "dependency")) {
                final String group = text(dependency, "groupId");
                final String scope = text(dependency, "scope");
                if ((group.equals("org.fuin.porelo") || group.equals("${project.groupId}"))
                        && !scope.equals("test")
                        && !scope.equals("provided")) {
                    found.add(text(dependency, "artifactId"));
                }
            }
        }
        return found;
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
```

The planted classes lie in the test sources, one in the module's package and one in a package no module lists:

```java
package org.fuin.porelo.agent.impl.example;

/** Breaks the package rule on purpose; only its test imports it. */
final class PlantedReach {
    private PlantedReach() {}

    static Object reach() {
        return new org.fuin.porelo.planted.Unlisted();
    }
}
```

```java
package org.fuin.porelo.planted;

/** A class in a package no module lists, which the planted reach uses. */
public final class Unlisted {}
```

A module with several modules' rules in one place (porelo's `architecture-tests`) keeps one map per module, keyed by
the module's directory, reads each `<module>/pom.xml`, and checks each rule on the classes of that module's packages.

> **END Shared Skill porelo-code** · sha256 `7713177305da542f`
