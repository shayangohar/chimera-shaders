// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.vulkanmod.render.model.quad.BakedQuadDeduplicator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;

final class QuadVerticesTest {
    /** Once VulkanMod stops this, ChimeraQuadVerticesMixin can go. */
    @Test
    void vulkanModStillSharesEqualVertices() {
        int[] first = BakedQuadDeduplicator.deduplicateVertices(new int[] {1, 2, 3, 4});
        assertSame(first, BakedQuadDeduplicator.deduplicateVertices(first.clone()));
    }
}
