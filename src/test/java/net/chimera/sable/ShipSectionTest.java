// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import net.chimera.shaderpack.MixinBytecode;
import net.vulkanmod.render.chunk.build.task.ChunkTask;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.MethodInsnNode;

/** When a ship's section asks for a build, and what it makes of the answer. */
final class ShipSectionTest {
    private Vector3dc camera = new Vector3d();
    private final ShipSection section = new ShipSection(() -> camera, 20_480_016, 64, 20_480_032);

    @Test
    void aChangeDuringABuildAsksForAnother() {
        assertTrue(section.due(), "a new section");
        section.building(ChunkTask.createBuildTask(section, null, true, section.begin()));
        assertFalse(section.due(), "its build is under way");
        section.setDirty(false);
        assertFalse(section.due(), "one build at a time");
        section.ended(false);
        assertTrue(section.due());
    }

    /** While a pack loads Sable still shows every ship, and building them all at once would hold up the game. */
    @Test
    void onlyAShipThatNothingShowsIsBuiltAtOnce() throws IOException {
        var build = MixinBytecode.instructionsThrough(MixinBytecode.nativeClass("net/chimera/sable/ShipBuilds"),
                "build");
        assertTrue(build.stream().anyMatch(instruction -> instruction instanceof MethodInsnNode call
                && call.owner.equals("net/chimera/sable/Ships") && call.name.equals("drawing")));
    }

    @Test
    void aSectionThatKeepsFailingIsLeftAloneUntilItChanges() {
        section.setDirtyAfterBuildFailure(section.begin());
        assertTrue(section.due(), "once");
        section.setDirtyAfterBuildFailure(section.begin());
        assertTrue(section.due(), "twice");
        section.setDirtyAfterBuildFailure(section.begin());
        assertFalse(section.due(), "three times");
        section.setDirty(true);
        section.setDirtyAfterBuildFailure(section.begin());
        assertTrue(section.due(), "it counts afresh");
    }

    @Test
    void aRestartOutdatesTheBuildBefore() {
        long before = section.begin();
        section.restart();
        assertNotEquals(before, section.getBuildRevision());
        long next = section.begin();
        section.setDirtyAfterBuildFailure(before);
        assertFalse(section.due(), "the old build's failure says nothing of the new one");
        assertEquals(next, section.getBuildRevision());
    }

    /** The groups are Sodium's, from the lowest bit: +x, +y, +z, -x, -y, -z and the rest. */
    @Test
    void onlyFacesTowardTheCameraAreDrawn() {
        camera = new Vector3d(20_480_024.0, 72.0, 20_480_040.0);
        assertEquals(0b1111111, section.facesInView(), "from inside");
        camera = new Vector3d(20_480_066.0, 72.0, 20_480_002.0);
        assertEquals(0b1110011, section.facesInView(), "from its +x and -z sides");
    }

    @Test
    void theCameraIsExactThatFarOut() {
        camera = new Vector3d(20_480_016.3, 65.7, 20_480_030.1);
        assertEquals(0.3, section.camera().x(), 1.0e-6);
        assertEquals(1.7, section.camera().y(), 1.0e-6);
        assertEquals(-1.9, section.camera().z(), 1.0e-6);
    }
}
