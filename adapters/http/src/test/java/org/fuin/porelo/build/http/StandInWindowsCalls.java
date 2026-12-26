package org.fuin.porelo.build.http;

import java.nio.file.Path;
import java.util.List;
import org.fuin.porelo.wire.WindowsCalls;

/**
 * What Porelo's own program brings on Windows and publishes nowhere, so an adapter can be started
 * there as Porelo starts it. It finds every program closed to others and bounds no memory: both are
 * Porelo's rules, tested there. The adapter's own lock on its socket does not pass through here.
 */
public final class StandInWindowsCalls implements WindowsCalls {

    private static final String ACCOUNT = "S-1-5-21-1";

    private static final int EVERY_RIGHT = 0x1F01FF;

    @Override
    public String account() {
        return ACCOUNT;
    }

    @Override
    public Security security(final Path file) {
        return new Security(ACCOUNT, List.of(new Entry(0, 0, EVERY_RIGHT, ACCOUNT)));
    }

    @Override
    public void createClosed(final Path folder) {
        throw new UnsupportedOperationException("the adapter makes and closes its socket's folder");
    }

    @Override
    public void hold(final Process process, final long bytes) {
        // No bound: what the adapter answers does not depend on it.
    }
}
