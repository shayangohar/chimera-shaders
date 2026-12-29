// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.MixinBytecode;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** Final draws straight onto the swapchain image only where nothing samples the output after it. */
final class ScreenOutputTest {
    private static final String PASS = "net/chimera/render/ChimeraMainPass";
    private static final String GENERATION = "net/chimera/framegen/FrameGeneration";

    @Test
    void whatSamplesTheOutputKeepsIt() throws IOException {
        List<AbstractInsnNode> code = ownCode(PASS, "finalDrawsToScreen");
        assertTrue(calls(code, GENERATION, "takesOutput"), "Frame Generation");
        assertTrue(code.stream().anyMatch(instruction -> instruction instanceof FieldInsnNode field
                && field.owner.equals("net/minecraft/client/Minecraft") && field.name.equals("screen")),
                "a screen's blur");
        assertTrue(calls(code, "net/minecraft/client/renderer/GameRenderer", "currentEffect"), "a spectator effect");
    }

    /** Frame Generation copies the output only in a frame that went through it: both turn on the same swapchain. */
    @Test
    void whatFrameGenerationCopiesIsInTheOutput() throws IOException {
        for (String method : List.of("takesOutput", "mayGenerate")) {
            assertTrue(calls(ownCode(GENERATION, method), "net/chimera/framegen/FrameGenerator", "ready"), method);
        }
        assertTrue(calls(ownCode(GENERATION, "wantsInputs"), GENERATION, "mayGenerate"));
        assertTrue(calls(ownCode("net/chimera/render/FrameGenerationFeed", "capture"), GENERATION, "wantsInputs"));
    }

    private static boolean calls(List<AbstractInsnNode> code, String owner, String name) {
        return code.stream().anyMatch(instruction -> instruction instanceof MethodInsnNode call
                && call.owner.equals(owner) && call.name.equals(name));
    }

    private static List<AbstractInsnNode> ownCode(String owner, String method) throws IOException {
        List<AbstractInsnNode> code = new ArrayList<>();
        MixinBytecode.nativeClass(owner).methods.stream().filter(candidate -> candidate.name.equals(method))
                .findFirst().orElseThrow().instructions.forEach(code::add);
        return code;
    }
}
