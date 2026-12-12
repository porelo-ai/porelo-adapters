package org.fuin.porelo.build.github.tracker;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethodCall;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

/**
 * A whole board's answer stays linear in its issues: only the cache's methods that run once per
 * call walk all of its issues, never one that runs for each issue answered. Walking all issues for
 * each issue made a board of 4000 issues cost about five times one of 2000.
 */
class CacheArchitectureTest {

    /**
     * The methods that may walk all issues: each runs once per call (the file's state, a poll's
     * changes, the open ids of one repository, the outside issues, the unlisted issues, the issues
     * shown, the issues a call names, the indexes); the issues around a named one come from the
     * indexes.
     */
    private static final Set<String> ONCE_PER_CALL =
            Set.of(
                    "state",
                    "openIds",
                    "outsideIds",
                    "changedSince",
                    "unlisted",
                    "named",
                    "shown",
                    "index");

    @Test
    void onlyMethodsThatRunOncePerCallWalkAllIssues() {
        final JavaClass cache =
                new ClassFileImporter().importPackagesOf(Cache.class).get(Cache.class);
        final Set<String> walking = new TreeSet<>();
        for (final JavaMethodCall call : cache.getMethodCallsFromSelf()) {
            if (call.getTarget().getOwner().getName().endsWith("Cache$Counted")
                    && call.getTarget().getName().equals("values")) {
                walking.add(call.getOrigin().getName());
            }
        }

        assertThat(walking)
                .as("the cache's methods that walk all issues")
                .isNotEmpty()
                .isSubsetOf(ONCE_PER_CALL);
    }
}
