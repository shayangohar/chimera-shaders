// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.MixinBytecode;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class PackLodsTest {
    @Test
    void withoutAPackTheyDrawPlain() {
        assertEquals(PackLods.Showing.PLAIN, PackLods.showing());
    }

    /** As in Iris the LODs' water blends over the deferred result, and the game's water comes over it. */
    @Test
    void theirWaterComesBetweenTheDeferredPassesAndTheGames() throws IOException {
        List<String> order = List.of("captureOpaqueDepthBeforeTranslucent", "endHeldLevelBatches", "drawHeld",
                "beforeWater", "beginTerrainLayerWindow");
        List<String> calls = new ArrayList<>();
        for (var instruction : MixinBytecode.instructionsThrough(
                MixinBytecode.nativeClass("net/chimera/mixin/WorldRendererMixin"), "chimera$terrainLayer")) {
            if (instruction instanceof MethodInsnNode call && order.contains(call.name)) calls.add(call.name);
        }
        assertEquals(order, calls);
    }
}
