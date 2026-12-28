package org.fuin.porelo.build.http.admin;

import org.jspecify.annotations.Nullable;

/**
 * Makes a repository once: reads first, creates only when none is there, and reads again when the
 * forge says the name is taken. A repository already there is answered only when it is the one
 * asked for: of the visibility asked and holding no commit; any other stands in Porelo's way and is
 * refused.
 */
public final class RepositoryMaker {

    /**
     * A repository as the forge shows it.
     *
     * @param isPrivate Whether it is private, or {@code null} when the forge did not say.
     * @param empty Whether it holds no commit.
     */
    public record Existing(@Nullable Boolean isPrivate, boolean empty) {}

    /** What the forge is asked; each call answers or throws an {@link AdminFailure}. */
    public interface Forge {

        /**
         * Reads the repository.
         *
         * @return What the token sees of it, or {@code null} when it sees none of that name.
         */
        @Nullable Existing existing();

        /**
         * Creates the repository; sent once.
         *
         * @throws Taken When the forge says a repository of that name is there.
         */
        void create();
    }

    /**
     * What a make answered.
     *
     * @param url The repository's https address.
     * @param created Whether this call made it; false for one already there.
     */
    public record Made(String url, boolean created) {}

    /** The forge says the name is taken. */
    public static final class Taken extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final @Nullable String said;

        /**
         * Constructor.
         *
         * @param said The forge's answer in the client's one line, or {@code null}.
         * @param cause What the forge's client threw, or {@code null}.
         */
        public Taken(@Nullable String said, @Nullable Throwable cause) {
            super("the name is taken", cause);
            this.said = said;
        }

        private String beside(String own) {
            return said == null ? own : own + ": " + said;
        }
    }

    private RepositoryMaker() {}

    /**
     * Makes the repository or answers the one there.
     *
     * @param forge The forge's calls.
     * @param url The repository's https address, as the caller builds it.
     * @param isPrivate The visibility asked.
     * @return Its address and whether this call made it.
     * @throws AdminFailure {@code Failed} for a repository that is there but not the one asked, or
     *     that the token cannot read.
     */
    public static Made make(Forge forge, String url, boolean isPrivate) {
        final Existing there = forge.existing();
        if (there != null) {
            return answered(there, url, isPrivate);
        }
        try {
            forge.create();
            return new Made(url, true);
        } catch (Taken ex) {
            final Existing raced = forge.existing();
            if (raced != null) {
                return answered(raced, url, isPrivate);
            }
            throw new AdminFailure(
                    AdminFailure.Kind.FAILED,
                    ex.beside(
                            "the forge holds a repository of that name that the token cannot read"),
                    ex.getCause());
        }
    }

    private static Made answered(Existing there, String url, boolean isPrivate) {
        if (!Boolean.valueOf(isPrivate).equals(there.isPrivate())) {
            throw new AdminFailure(
                    AdminFailure.Kind.FAILED,
                    "a repository of that name already stands with other visibility");
        }
        if (!there.empty()) {
            throw new AdminFailure(
                    AdminFailure.Kind.FAILED, "a repository of that name already stands");
        }
        return new Made(url, false);
    }
}
