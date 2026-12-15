// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ChunkLoadingTest {
    @Test
    void autoStartsAsManyBuildersAsSodium() {
        assertEquals(1, ChunkLoading.sodiumBuilders(2));
        assertEquals(2, ChunkLoading.sodiumBuilders(8));
        assertEquals(6, ChunkLoading.sodiumBuilders(12));
        assertEquals(10, ChunkLoading.sodiumBuilders(16));
        assertEquals(10, ChunkLoading.sodiumBuilders(32), "Sodium stops at ten");
    }
}
