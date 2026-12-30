// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.sprite;

import org.junit.jupiter.api.BeforeAll;

/** The same where the CPU can't write device memory, so that the frames are staged there. */
final class AtlasAnimationsStagedTest extends AtlasAnimationsTest {
    @BeforeAll
    static void withoutResizableBar() {
        System.setProperty("chimera.flywheel.ignoreResizableBar", "true");
    }
}
