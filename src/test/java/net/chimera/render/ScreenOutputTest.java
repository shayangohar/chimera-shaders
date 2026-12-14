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

    @Test
    void whatSamplesTheOutputKeepsIt() throws IOException {
        List<AbstractInsnNode> code = ownCode("finalDrawsToScreen");
        assertTrue(calls(code, "net/chimera/framegen/FrameGeneration", "active"), "Frame Generation");
        assertTrue(code.stream().anyMatch(instruction -> instruction instanceof FieldInsnNode field
                && field.owner.equals("net/minecraft/client/Minecraft") && field.name.equals("screen")),
                "a screen's blur");
        assertTrue(calls(code, "net/minecraft/client/renderer/GameRenderer", "currentEffect"), "a spectator effect");
    }

    private static boolean calls(List<AbstractInsnNode> code, String owner, String name) {
        return code.stream().anyMatch(instruction -> instruction instanceof MethodInsnNode call
                && call.owner.equals(owner) && call.name.equals(name));
    }

    private static List<AbstractInsnNode> ownCode(String method) throws IOException {
        List<AbstractInsnNode> code = new ArrayList<>();
        MixinBytecode.nativeClass(PASS).methods.stream().filter(candidate -> candidate.name.equals(method))
                .findFirst().orElseThrow().instructions.forEach(code::add);
        return code;
    }
}
