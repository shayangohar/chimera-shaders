// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.MixinBytecode;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The frame hands DLSS the image the window would show, and the resolve draws what DLSS returns. */
final class PackFinalUpscaleTest {
    private static final String UPSCALE = "net/chimera/render/PackFinalUpscale";
    private static final String PASS = "net/chimera/render/ChimeraMainPass";

    /** Both the final pass and a pack without one resolve the upscale's result, not the image they gave it. */
    @Test
    void theResolveDrawsWhatTheUpscaleReturns() throws IOException {
        List<AbstractInsnNode> code = MixinBytecode.instructionsThrough(
                MixinBytecode.nativeClass("net/chimera/render/PackPostChain"), "finishPackFinalBeforeHand").stream()
                .filter(instruction -> instruction.getOpcode() >= 0).toList();
        int upscales = 0;
        for (int index = 0; index < code.size(); index++) {
            if (!calls(code.get(index), UPSCALE, "upscale")) continue;
            upscales++;
            // the result goes straight to the resolve as its image
            assertTrue(calls(code.get(index + 1), PASS, "resolveWorldToOutput"), "upscale at instruction " + index);
        }
        assertEquals(2, upscales);
    }

    private static boolean calls(AbstractInsnNode instruction, String owner, String name) {
        return instruction instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name);
    }
}
