package org.fuin.porelo.build.github.issues;

import org.apache.fory.Fory;
import org.apache.fory.ThreadSafeFory;
import org.apache.fory.config.CompatibleMode;
import org.fuin.porelo.issues.api.TrackerIssue;

/**
 * The serializer of a board copy's file: Apache Fory in compatible mode with every class
 * registered, so a file names no class a reader has not agreed to and a later field added to a
 * record still reads. It is built when the image is, as Fory's native support requires.
 */
final class BoardCopyFory {

    private static final ThreadSafeFory FORY = create();

    private BoardCopyFory() {}

    private static ThreadSafeFory create() {
        // Codegen needs a compiler at run time, which the native image has none of.
        final ThreadSafeFory fory =
                Fory.builder()
                        .withXlang(false)
                        .withCompatibleMode(CompatibleMode.COMPATIBLE)
                        .requireClassRegistration(true)
                        .withCodegen(false)
                        .buildThreadSafeFory();
        fory.register(BoardCopyFiles.Stored.class);
        fory.register(BoardCopyFiles.StoredField.class);
        fory.register(TrackerIssue.class);
        fory.register(TrackerIssue.Standing.class);
        // Fory's GraalVM registry takes only the serializers made here, while the image is built;
        // without them every write and read of the native adapter fails as not registered.
        fory.ensureSerializersCompiled();
        return fory;
    }

    /** {@return the bytes of a stored board} */
    static byte[] write(final BoardCopyFiles.Stored stored) {
        return FORY.serialize(stored);
    }

    /** {@return the stored board the bytes hold, or fails when they hold anything else} */
    static BoardCopyFiles.Stored read(final byte[] bytes) {
        return (BoardCopyFiles.Stored) FORY.deserialize(bytes);
    }
}
