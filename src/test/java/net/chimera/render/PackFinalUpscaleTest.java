// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.Upscaling;
import net.chimera.shaderpack.MixinBytecode;
import net.chimera.upscale.Upscale;
import net.chimera.upscale.UpscaleQuality;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** The frame hands DLSS the image the window would show, and the resolve draws what DLSS returns. */
final class PackFinalUpscaleTest {
    private static final String UPSCALE = "net/chimera/render/PackFinalUpscale";
    private static final String PASS = "net/chimera/render/ChimeraMainPass";
    private static final String POST_CHAIN = "net/chimera/render/PackPostChain";

    /** Final, a pack without final, and a frame with the post chain off all resolve what the upscale returns. */
    @Test
    void theResolveDrawsWhatTheUpscaleReturns() throws IOException {
        // final, no final, and a split whose tail didn't run
        assertEquals(3, upscalesResolved(POST_CHAIN, "finishPackFinalBeforeHand"));
        assertEquals(1, upscalesResolved(PASS, "finishLevelSegment"));
    }

    /** The final path upscales final's own image, not another pack image. */
    @Test
    void finalUpscalesItsOwnImage() throws IOException {
        List<AbstractInsnNode> code = ownCode(POST_CHAIN, "finishPackFinalBeforeHand");
        int rendered = firstCall(code, 0, POST_CHAIN, "renderPackFinal");
        int upscale = firstCall(code, rendered, UPSCALE, "upscale");
        assertTrue(code.get(rendered + 1) instanceof VarInsnNode stored && stored.getOpcode() == Opcodes.ASTORE
                && code.get(upscale - 1) instanceof VarInsnNode loaded && loaded.getOpcode() == Opcodes.ALOAD
                && loaded.var == stored.var);
    }

    /** A skipped final shows colortex0 from before final, which may not be display-ready, so DLSS is skipped too. */
    @Test
    void aSkippedFinalStretches() throws IOException {
        List<AbstractInsnNode> code = ownCode(POST_CHAIN, "finishPackFinalBeforeHand");
        for (int index = firstCall(code, 0, POST_CHAIN, "finalStageRunnable") + 1;
             code.get(index).getOpcode() != Opcodes.RETURN; index++) {
            assertFalse(calls(code.get(index), POST_CHAIN, "upscaleWorldWithoutFinal")
                    || calls(code.get(index), UPSCALE, "upscale"), "DLSS at instruction " + index);
        }
    }

    /** Without final, the world image reaches the output once: through DLSS when it runs, else stretched. */
    @Test
    void withoutFinalTheWorldResolvesOnce() throws IOException {
        List<AbstractInsnNode> code = ownCode(POST_CHAIN, "upscaleWorldWithoutFinal");
        int runs = firstCall(code, 0, UPSCALE, "runs");
        assertEquals(Opcodes.IFEQ, code.get(runs + 1).getOpcode());
        assertTrue(code.subList(0, runs).stream().noneMatch(instruction -> calls(instruction, UPSCALE, "upscale")
                || calls(instruction, PASS, "resolveWorldToOutput")));
        int upscaled = firstCall(code, runs, PASS, "resolveWorldToOutput");
        firstCall(code, upscaled, PASS, "resolvePackWorldToOutput");
    }

    /** The world image reaches the output only in frames whose final doesn't draw it. */
    @Test
    void theWorldResolvesOnlyWhereFinalDoesNot() throws IOException {
        List<AbstractInsnNode> level = ownCode(PASS, "resolveLevel");
        int finish = firstCall(level, 0, POST_CHAIN, "finishPackFinalBeforeHand");
        assertTrue(level.subList(0, finish).stream().noneMatch(instruction -> resolves(instruction)
                || calls(instruction, PASS, "resolveWorldToOutput")), "a resolve before final");
        List<AbstractInsnNode> code = ownCode(POST_CHAIN, "finishPackFinalBeforeHand");
        int rendered = firstCall(code, 0, POST_CHAIN, "renderPackFinal");
        // the post chain off and a skipped final
        assertEquals(2, code.subList(0, rendered).stream().filter(PackFinalUpscaleTest::resolves).count());
        assertTrue(code.subList(rendered, code.size()).stream().noneMatch(PackFinalUpscaleTest::resolves));
    }

    private static boolean resolves(AbstractInsnNode instruction) {
        return calls(instruction, PASS, "resolvePackWorldToOutput");
    }

    /** The upscaler gets the image whose format it can read, which is a copy where the pack's own has no name. */
    @Test
    void theUpscalerTakesTheReadableImage() throws IOException {
        List<AbstractInsnNode> code = MixinBytecode.nativeClass(UPSCALE).methods.stream()
                .filter(method -> method.name.equals("upscale"))
                .map(method -> Arrays.stream(method.instructions.toArray()).filter(node -> node.getOpcode() >= 0)
                        .toList())
                .filter(body -> body.stream().anyMatch(node -> calls(node, UPSCALE, "instance")))
                .findFirst().orElseThrow();
        int readable = firstCall(code, 0, UPSCALE, "readable");
        int colour = firstCall(code, readable, UPSCALE, "colour");
        assertTrue(code.get(readable + 1) instanceof VarInsnNode stored && stored.getOpcode() == Opcodes.ASTORE
                && code.get(colour - 1) instanceof VarInsnNode loaded && loaded.var == stored.var);
    }

    /** DLSS takes only an image at the size the targets were made for, while it still runs. */
    @Test
    void dlssTakesOnlyItsRenderSize() {
        Upscale quality = new Upscale(Upscaling.DLSS, UpscaleQuality.QUALITY, 1707, 960);
        assertTrue(PackFinalUpscale.runs(quality, true, true, 1707, 960));
        assertFalse(PackFinalUpscale.runs(null, true, true, 1707, 960), "targets made without DLSS");
        assertFalse(PackFinalUpscale.runs(quality, false, true, 1707, 960), "DLSS failed since");
        assertFalse(PackFinalUpscale.runs(quality, true, false, 1707, 960), "no window target");
        assertFalse(PackFinalUpscale.runs(quality, true, true, 2560, 1440), "an image at another size");
    }

    /** How many upscales {@code method} makes, each checked to go straight to the resolve as its image. */
    private static int upscalesResolved(String owner, String method) throws IOException {
        List<AbstractInsnNode> code = MixinBytecode.instructionsThrough(MixinBytecode.nativeClass(owner), method)
                .stream().filter(instruction -> instruction.getOpcode() >= 0).toList();
        int upscales = 0;
        for (int index = 0; index < code.size(); index++) {
            if (!calls(code.get(index), UPSCALE, "upscale")) continue;
            upscales++;
            assertTrue(calls(code.get(index + 1), PASS, "resolveWorldToOutput")
                    || calls(code.get(index + 1), PASS, "showFinal"), method + " at " + index);
        }
        return upscales;
    }

    /** {@code method}'s own instructions, without labels, line numbers or frames. */
    private static List<AbstractInsnNode> ownCode(String owner, String method) throws IOException {
        List<AbstractInsnNode> code = new ArrayList<>();
        MixinBytecode.nativeClass(owner).methods.stream().filter(candidate -> candidate.name.equals(method))
                .findFirst().orElseThrow().instructions.forEach(code::add);
        return code.stream().filter(instruction -> instruction.getOpcode() >= 0).toList();
    }

    private static int firstCall(List<AbstractInsnNode> code, int from, String owner, String name) {
        for (int index = from; index < code.size(); index++) {
            if (calls(code.get(index), owner, name)) return index;
        }
        return fail("no call to " + name);
    }

    private static boolean calls(AbstractInsnNode instruction, String owner, String name) {
        return instruction instanceof MethodInsnNode call && call.owner.equals(owner) && call.name.equals(name);
    }
}
