// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The NaN guard stays only where a NaN survives the write: a blended or float attachment. */
final class NanGuardSpecializationTest {
    private static final int RGBA8 = 37;
    private static final int RGB10_A2 = 64;
    private static final int RGBA16F = 97;
    private static final int R11F_G11F_B10F = 122;

    @Test
    void anUnblendedFixedPointTargetStoresNanAsZero() {
        assertFalse(NanGuardSpecialization.guarded(false, RGBA8));
        assertFalse(NanGuardSpecialization.guarded(false, RGB10_A2));
    }

    @Test
    void aBlendOrFloatTargetKeepsTheGuard() {
        // NVIDIA's GL blend drops a zero-weighted NaN, Vulkan's keeps it (RenderPearl's rain and name tags)
        assertTrue(NanGuardSpecialization.guarded(true, RGBA8));
        assertTrue(NanGuardSpecialization.guarded(false, RGBA16F));
        assertTrue(NanGuardSpecialization.guarded(false, R11F_G11F_B10F));
        // a format the pipeline cannot name
        assertTrue(NanGuardSpecialization.guarded(false, 0));
    }
}
