// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

/**
 * Remembers what ran when instancing failed, so that the next pack, or the same one loaded again, gets a try of its
 * own. Render thread only.
 */
final class Demotion {
    private boolean failed;
    /** What stands for the programs that ran then; null where there was no main pass to ask. */
    private Object load;

    /** Notes a failure under {@code current}; false when that one is known to fail. */
    boolean failed(Object current) {
        if (holds(current)) return false;
        failed = true;
        load = current;
        return true;
    }

    /** Whether instancing stays off while {@code current} runs. A load never comes back, so one gone is forgotten. */
    boolean holds(Object current) {
        if (failed && load != current) forgive();
        return failed;
    }

    void forgive() {
        failed = false;
        load = null;
    }
}
