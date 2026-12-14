// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.MixinBytecode;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.fail;

/** After the level, post reads the world depth itself as depthtex0, as Iris does, rather than a copy of it. */
final class LiveSceneDepthTest {
    private static final String CAPTURE = "net/chimera/render/OpaqueDepthCapture";
    private static final String TARGETS = "net/chimera/render/PackDepthTargets";
    private static final String TAIL = "net/chimera/render/PackPostTail";

    /** DLSS's window-size tail blits a colour copy, so the depth serves only without it; the copy stands in. */
    @Test
    void theCopyStandsInOnlyWhereTheDepthCannotServe() throws IOException {
        List<AbstractInsnNode> code = ownCode(CAPTURE, "captureWorldDepth");
        int tail = firstCall(code, 0, TAIL, "active");
        firstCall(code, firstCall(code, tail, TARGETS, "serveLiveScene"), TARGETS, "captureScene");
    }

    private static List<AbstractInsnNode> ownCode(String owner, String method) throws IOException {
        List<AbstractInsnNode> code = new ArrayList<>();
        MixinBytecode.nativeClass(owner).methods.stream().filter(candidate -> candidate.name.equals(method))
                .findFirst().orElseThrow().instructions.forEach(code::add);
        return code.stream().filter(instruction -> instruction.getOpcode() >= 0).toList();
    }

    private static int firstCall(List<AbstractInsnNode> code, int from, String owner, String name) {
        for (int index = from; index < code.size(); index++) {
            if (code.get(index) instanceof MethodInsnNode call && call.owner.equals(owner)
                    && call.name.equals(name)) {
                return index;
            }
        }
        return fail("no call to " + name);
    }
}
