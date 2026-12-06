// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.MixinBytecode;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The frame hands DLSS the image the window would show, and the resolve draws what DLSS returns. */
final class PackFinalUpscaleTest {
    private static final String UPSCALE = "net/chimera/render/PackFinalUpscale";
    private static final String PASS = "net/chimera/render/ChimeraMainPass";
    private static final String POST_CHAIN = "net/chimera/render/PackPostChain";

    /**
     * The final pass, a pack without one, and a frame whose post chain is off all resolve the upscale's result,
     * not the image they gave it.
     */
    @Test
    void theResolveDrawsWhatTheUpscaleReturns() throws IOException {
        assertEquals(2, upscalesResolved(POST_CHAIN, "finishPackFinalBeforeHand"));
        assertEquals(1, upscalesResolved(PASS, "finishLevelSegment"));
    }

    /**
     * A pack whose final is skipped shows colortex0 from before final, which need not be display-ready, so the
     * frame returns after the check without reaching DLSS.
     */
    @Test
    void aSkippedFinalStretches() throws IOException {
        List<AbstractInsnNode> code = new ArrayList<>();
        MixinBytecode.nativeClass(POST_CHAIN).methods.stream()
                .filter(method -> method.name.equals("finishPackFinalBeforeHand")).findFirst().orElseThrow()
                .instructions.forEach(code::add);
        int check = 0;
        while (!calls(code.get(check), POST_CHAIN, "finalStageRunnable")) check++;
        for (int index = check + 1; code.get(index).getOpcode() != Opcodes.RETURN; index++) {
            assertFalse(calls(code.get(index), POST_CHAIN, "upscaleWorldWithoutFinal")
                    || calls(code.get(index), UPSCALE, "upscale"), "DLSS at instruction " + index);
        }
    }

    /** How many upscales {@code method} makes, each checked to go straight to the resolve as its image. */
    private static int upscalesResolved(String owner, String method) throws IOException {
        List<AbstractInsnNode> code = MixinBytecode.instructionsThrough(MixinBytecode.nativeClass(owner), method)
                .stream().filter(instruction -> instruction.getOpcode() >= 0).toList();
        int upscales = 0;
        for (int index = 0; index < code.size(); index++) {
            if (!calls(code.get(index), UPSCALE, "upscale")) continue;
            upscales++;
            assertTrue(calls(code.get(index + 1), PASS, "resolveWorldToOutput"), method + " at " + index);
        }
        return upscales;
    }

    private static boolean calls(AbstractInsnNode instruction, String owner, String name) {
        return instruction instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name);
    }
}
