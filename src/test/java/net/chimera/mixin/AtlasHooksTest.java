// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.testing.AppliedMixins;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** The atlas's hooks aren't required, so that the game would start without them; here they must be there. */
final class AtlasHooksTest {
    private static final String ATLAS = "net.minecraft.client.renderer.texture.TextureAtlas";

    @Test
    void theAtlasAsksForItsImageAndHandsItsTickersOver() throws Exception {
        ClassNode atlas = new ClassNode();
        new ClassReader(new AppliedMixins(List.of("net.chimera.mixin.ChimeraAtlasAnimationMixin")).apply(ATLAS))
                .accept(atlas, 0);
        assertTrue(calls(atlas, "upload").anyMatch(name -> name.contains("chimera$prepareImage")));
        assertTrue(calls(atlas, "upload").noneMatch("prepareImage"::equals), "wrapped, not made twice");
        assertTrue(calls(atlas, "cycleAnimationFrames").anyMatch(name -> name.contains("chimera$animate")));
        assertTrue(calls(atlas, "clearTextureData").anyMatch(name -> name.contains("chimera$clearAnimations")));
    }

    private static Stream<String> calls(ClassNode type, String method) {
        return type.methods.stream().filter(found -> found.name.equals(method))
                .flatMap(found -> Stream.of(found.instructions.toArray()))
                .filter(MethodInsnNode.class::isInstance).map(call -> ((MethodInsnNode) call).name);
    }
}
