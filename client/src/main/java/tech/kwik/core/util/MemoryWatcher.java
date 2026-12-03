package tech.kwik.core.util;

import tech.kwik.core.log.Logger;

/**
 * Android replacement for Kwik's MemoryWatcher.
 *
 * The upstream class subscribes to JMX memory pool notifications via
 * {@code java.lang.management.ManagementFactory}, which is not part of the
 * Android runtime and crashes {@code ServerConnectorImpl} on construction.
 * The watcher only logs memory pressure, so a no-op is functionally equivalent.
 * The original class is stripped from the Kwik jar in {@code client/build.gradle.kts}.
 */
public class MemoryWatcher {

    public static final int MIN_LOG_INTERVAL_SECONDS = 30;
    public static final int MIN_PERCENTAGE_DELTA = 5;

    public MemoryWatcher(int threshold, Logger log) {
        // intentionally empty
    }
}
