// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.api.material.Material;
import java.util.ArrayList;
import java.util.List;
import net.chimera.flywheel.vanilla.GameModelMaterial.Program;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import org.junit.jupiter.api.Test;

/** The first chest or sign of a pack's session finds its program and pipelines made. */
final class FirstBlockEntitiesTest {
    private final FirstBlockEntities first = new FirstBlockEntities();
    private final List<String> asked = new ArrayList<>();
    private PackProgram compiled;
    private RuntimeException broken;
    private boolean windowOpens = true;
    private final FirstBlockEntities.Lane lane = new FirstBlockEntities.Lane() {
        @Override
        public void start() {
            asked.add("start");
        }

        @Override
        public PackProgram program() {
            asked.add("program");
            if (broken != null) throw broken;
            return compiled;
        }

        @Override
        public boolean expect(PackProgram program, List<Material> materials) {
            asked.add(materials.size() + " pipelines");
            return windowOpens;
        }
    };

    private List<String> frame(Family family, boolean loading) {
        asked.clear();
        first.prepare(family, lane, loading);
        return List.copyOf(asked);
    }

    @Test
    void whileThePackLoadsNothingIsWaitedFor() {
        assertEquals(List.of("start"), frame(Family.BLOCK, true));
        assertEquals(List.of("start"), frame(Family.BLOCK, true));
        assertEquals(List.of("program"), frame(Family.BLOCK, false), "still compiling");
    }

    @Test
    void eachLanesPipelinesAreAskedForOnce() {
        compiled = new PackProgram(null, List.of());
        windowOpens = false;
        assertEquals(List.of("program", "2 pipelines"), frame(Family.BLOCK, false));
        windowOpens = true;
        assertEquals(List.of("program", "2 pipelines"), frame(Family.BLOCK, false), "no window opened before");
        assertEquals(List.of(), frame(Family.BLOCK, false));
        assertEquals(List.of("program", "2 pipelines"), frame(Family.SHADOW_BLOCK, false));
    }

    @Test
    void aProgramThatDoesNotBuildIsLeftToTheDrawThatNeedsIt() {
        broken = new IllegalStateException("no such varying");
        assertEquals(List.of("program"), frame(Family.BLOCK, false));
        assertEquals(List.of(), frame(Family.BLOCK, false));
    }

    @Test
    void aChestAndASignAreBothCovered() {
        assertEquals(List.of(true, false),
                FirstBlockEntities.MATERIALS.stream().map(Material::backfaceCulling).toList());
        assertTrue(FirstBlockEntities.MATERIALS.stream().allMatch(material -> PackLanes.gameModel(material)
                && PackLanes.program(material) == Program.BLOCK_ENTITY));
    }
}
