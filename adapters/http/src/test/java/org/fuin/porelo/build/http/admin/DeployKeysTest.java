package org.fuin.porelo.build.http.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntFunction;
import org.fuin.porelo.build.http.RepositoryAddress;
import org.junit.jupiter.api.Test;

class DeployKeysTest {

    private static final String KEY =
            "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIFixtureFixture1234 host";

    private final List<String> writes = new ArrayList<>();

    private DeployKeys keys(IntFunction<List<DeployKey>> pages, AdminFailure removal) {
        return new DeployKeys(
                new DeployKeys.Forge() {
                    @Override
                    public List<DeployKey> page(int page, int perPage) {
                        return pages.apply(page);
                    }

                    @Override
                    public DeployKey add(String title, String key, boolean readOnly) {
                        writes.add("add " + title);
                        return new DeployKey("500", title, key, readOnly);
                    }

                    @Override
                    public void remove(long id) {
                        writes.add("remove " + id);
                        if (removal != null) {
                            throw removal;
                        }
                    }
                },
                100);
    }

    private static List<DeployKey> one(String id) {
        return List.of(new DeployKey(id, "t", "ssh-rsa " + id, true));
    }

    private static AdminFailure.Kind kindOf(Runnable call) {
        try {
            call.run();
        } catch (AdminFailure failure) {
            return failure.kind();
        }
        throw new AssertionError("no failure");
    }

    /** A forge whose every page holds one new key, recording the page size each asks. */
    private static DeployKeys.Forge endless(List<Integer> asked) {
        return new DeployKeys.Forge() {
            @Override
            public List<DeployKey> page(int page, int perPage) {
                asked.add(perPage);
                return one("" + page);
            }

            @Override
            public DeployKey add(String title, String key, boolean readOnly) {
                throw new AssertionError("nothing is added");
            }

            @Override
            public void remove(long id) {
                throw new AssertionError("nothing is removed");
            }
        };
    }

    @Test
    void aSmallerPageSizeReadsAsManyKeysOverMorePages() {
        final List<Integer> asked = new ArrayList<>();
        final DeployKeys keys = new DeployKeys(endless(asked), 50);

        assertThat(kindOf(keys::list))
                .as("a list that does not end is failed at the bound")
                .isEqualTo(AdminFailure.Kind.FAILED);
        assertThat(asked)
                .as("every page asks 50, and the bound reaches as many keys as at 100")
                .hasSize(DeployKeys.MOST_KEYS / 50)
                .containsOnly(50);
    }

    @Test
    void aPageSizeOutsideTheBoundIsRefused() {
        assertThatThrownBy(() -> new DeployKeys(endless(new ArrayList<>()), 0))
                .as("no page asks for nothing")
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(
                        () -> new DeployKeys(endless(new ArrayList<>()), DeployKeys.MOST_KEYS + 1))
                .as("no page asks for more than the list's bound")
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aListEndsOnlyAtAnEmptyPage() {
        assertThat(keys(p -> p == 1 ? one("1") : List.of(), null).list()).hasSize(1);
        assertThat(keys(p -> p < 4 ? one("" + p) : List.of(), null).list()).hasSize(3);
    }

    @Test
    void aListThatRepeatsAKeyOrDoesNotEndWithinTheBoundIsFailed() {
        assertThat(kindOf(() -> keys(p -> one("1"), null).list()))
                .isEqualTo(AdminFailure.Kind.FAILED);
        assertThat(kindOf(() -> keys(p -> one("" + p), null).list()))
                .isEqualTo(AdminFailure.Kind.FAILED);
    }

    @Test
    void aKeyIsAddedOnlyWhenItsMaterialIsNotThere() {
        final DeployKeys held =
                keys(
                        p -> p == 1 ? List.of(new DeployKey("3", "x", KEY + "2", true)) : List.of(),
                        null);
        assertThat(held.add("host", KEY, true)).isEqualTo(new DeployKeys.Added("3", false));
        assertThat(writes).isEmpty();

        assertThat(keys(p -> List.of(), null).add("host", KEY, true))
                .isEqualTo(new DeployKeys.Added("500", true));
        assertThat(writes).containsExactly("add host");
    }

    @Test
    void theSameMaterialWithOtherAccessIsRefusedInBothDirections() {
        for (final boolean held : new boolean[] {true, false}) {
            final DeployKeys keys =
                    keys(
                            p -> p == 1 ? List.of(new DeployKey("3", "x", KEY, held)) : List.of(),
                            null);
            assertThat(kindOf(() -> keys.add("host", KEY, !held)))
                    .isEqualTo(AdminFailure.Kind.FAILED);
            assertThat(keys.add("host", KEY, held)).isEqualTo(new DeployKeys.Added("3", false));
        }
        assertThat(writes).isEmpty();
    }

    @Test
    void aKeyGoneAlreadyIsDoneUnlessItIsStillListed() {
        final AdminFailure gone = new AdminFailure(AdminFailure.Kind.NO_SUCH_REPOSITORY, "gone");
        keys(p -> List.of(), gone).remove(9);
        assertThat(writes).containsExactly("remove 9");

        assertThat(kindOf(() -> keys(p -> p == 1 ? one("9") : List.of(), gone).remove(9)))
                .isEqualTo(AdminFailure.Kind.FAILED);
    }

    @Test
    void aRemovalThatFailsOtherwiseIsPassedOn() {
        final AdminFailure limited = AdminFailure.rateLimited(4);
        assertThat(kindOf(() -> keys(p -> p == 1 ? one("1") : List.of(), limited).remove(1)))
                .isEqualTo(AdminFailure.Kind.RATE_LIMITED);
    }

    @Test
    void theKeyIsNeverInADeployKeysText() {
        assertThat(new DeployKey("1", "t", KEY, true).toString()).doesNotContain("AAAAC3");
    }

    @Test
    void keyMaterialIgnoresTheCommentAndRefusesWhatIsNoKey() {
        assertThat(KeyMaterial.same(KEY, KEY.replace(" host", "  other comment"))).isTrue();
        assertThat(KeyMaterial.same(KEY, "ssh-rsa " + KEY.split(" ")[1])).isFalse();
        assertThat(KeyMaterial.valid(KEY)).isTrue();
        assertThat(KeyMaterial.valid("ssh-ed25519")).isFalse();
        assertThat(KeyMaterial.valid(KEY + "\nssh-rsa AAAAAAAAAAAAAAAAAAAA")).isFalse();
        assertThatThrownBy(() -> RepositoryAddress.parse("x", "https://h/"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aKeyLineIsBoundedAndHoldsNoControlOrSeparatorCharacter() {
        final String base = KEY.substring(0, KEY.lastIndexOf(' '));
        assertThat(KeyMaterial.valid(base + " " + "c".repeat(256))).isTrue();
        assertThat(KeyMaterial.valid(base + " " + "c".repeat(257))).isFalse();
        for (final String bad : new String[] {"\u2028", "\u2029", "\u0085", "\u0000", "\t"}) {
            assertThat(KeyMaterial.valid(base + " a" + bad + "b")).as(bad).isFalse();
        }
    }

    @Test
    void anAddressIsReadOnUnderThePrefixOfTheInstance() {
        final String root = "https://forge.example.test/git/";
        assertThat(RepositoryAddress.parse(root + "o/n.git", root))
                .isEqualTo(new RepositoryAddress("o", "n"));
        assertThat(RepositoryAddress.parse("git@forge.example.test:o/n.git", root))
                .isEqualTo(new RepositoryAddress("o", "n"));
        assertThatThrownBy(() -> RepositoryAddress.parse("git@elsewhere:o/n.git", root))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RepositoryAddress.parse("ssh://git@elsewhere:2222/o/n", root))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> RepositoryAddress.parse("https://forge.example.test/o/n", root))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aNameTakenAMomentAgoIsReadAgain() {
        final var calls = new ArrayList<String>();
        assertThat(
                        RepositoryMaker.make(
                                new RepositoryMaker.Forge() {
                                    @Override
                                    public RepositoryMaker.Existing existing() {
                                        calls.add("read");
                                        return calls.size() > 1
                                                ? new RepositoryMaker.Existing(true, true)
                                                : null;
                                    }

                                    @Override
                                    public void create() {
                                        calls.add("create");
                                        throw new RepositoryMaker.Taken(null, null);
                                    }
                                },
                                "https://h/o/n",
                                true))
                .isEqualTo(new RepositoryMaker.Made("https://h/o/n", false));
        assertThat(calls).containsExactly("read", "create", "read");
    }
}
