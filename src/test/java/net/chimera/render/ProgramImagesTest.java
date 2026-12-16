// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.ProgramImageBindingManifest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static net.chimera.shaderpack.ProgramImageBindingManifest.Kind.COLOR_TARGET;
import static net.chimera.shaderpack.ProgramImageBindingManifest.Kind.MATERIAL_MAP;
import static net.chimera.shaderpack.ProgramImageBindingManifest.Kind.TARGET_IMAGE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a program's name and manifest decide for all its draws. */
final class ProgramImagesTest {
    @Test
    void theNameDecidesThePass() {
        assertPass("gbuffers_block", false, true, true);
        assertPass("gbuffers_hand", false, true, true);
        assertPass("shadow", false, true, false);
        assertPass("shadowcomp1", true, true, false);
        assertPass("composite3", true, false, false);
        assertPass("final", true, false, false);
    }

    @Test
    void theManifestDecidesTheRest() {
        ProgramImages plain = program("gbuffers_hand", entry(3, COLOR_TARGET, "colortex3"));
        assertFalse(plain.materialMaps());
        assertEquals(List.of(), plain.storedTargets());

        var stores = new ProgramImageBindingManifest.Entry[] {entry(16, TARGET_IMAGE, "colortex9"),
                entry(17, TARGET_IMAGE, "colortex4"), entry(18, TARGET_IMAGE, "colortex9"),
                entry(25, MATERIAL_MAP, "normals")};
        assertTrue(program("gbuffers_hand", stores).materialMaps());
        assertEquals(List.of(4, 9), program("gbuffers_hand", stores).storedTargets());
        assertEquals(List.of(), program("composite", stores).storedTargets(), "a post pass holds its own");
    }

    private static void assertPass(String name, boolean fullscreen, boolean world, boolean jittered) {
        ProgramImages program = program(name);
        assertEquals(fullscreen, program.fullscreen(), name + " fullscreen");
        assertEquals(world, program.world(), name + " reads world targets");
        assertEquals(jittered, program.jittered(), name + " takes DLSS's jitter");
    }

    private static ProgramImages program(String name, ProgramImageBindingManifest.Entry... entries) {
        return ProgramImages.of(name, new ProgramImageBindingManifest(List.of(entries)), Set.of());
    }

    private static ProgramImageBindingManifest.Entry entry(int slot, ProgramImageBindingManifest.Kind kind,
            String resource) {
        return new ProgramImageBindingManifest.Entry("Sampler" + slot, slot, 1, 63, kind, resource, 0, slot, resource);
    }
}
