// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import java.util.EnumSet;
import java.util.Set;
import net.chimera.flywheel.vanilla.GameModelMaterial.Program;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The game draws an entity until every program its instances draw with has drawn. */
final class DrawnProgramsTest {
    private static final Set<Program> ENTITY = EnumSet.of(Program.ENTITY);
    private static final Set<Program> BOTH = EnumSet.of(Program.ENTITY, Program.ENTITY_TRANSLUCENT);

    @AfterEach
    void reset() {
        DrawnPrograms.reset();
    }

    private static void frame(Program program, boolean... draws) {
        for (boolean drew : draws) {
            DrawnPrograms.note(new GameModelMaterial(SimpleMaterial.builder(), program, null), drew);
        }
        DrawnPrograms.settle();
    }

    @Test
    void aProgramCountsOnceItsDrawsGoThrough() {
        assertFalse(DrawnPrograms.include(ENTITY));
        frame(Program.ENTITY, false);
        assertFalse(DrawnPrograms.include(ENTITY));
        frame(Program.ENTITY, true, false);
        assertFalse(DrawnPrograms.include(ENTITY), "the shadow's still compiles");
        frame(Program.ENTITY, true, true);
        assertTrue(DrawnPrograms.include(ENTITY));
        assertFalse(DrawnPrograms.include(BOTH));
    }

    @Test
    void itStaysWhileNothingDrawsWithItAndGoesWhenADrawIsLeftOut() {
        frame(Program.ENTITY, true);
        frame(Program.ENTITY_TRANSLUCENT, true);
        assertTrue(DrawnPrograms.include(BOTH));
        DrawnPrograms.note(new GameModelMaterial(SimpleMaterial.builder(), Program.ENTITY, null), false);
        assertFalse(DrawnPrograms.include(ENTITY), "at once, as another pack's program compiles");
        DrawnPrograms.settle();
        assertFalse(DrawnPrograms.include(ENTITY));
        frame(Program.ENTITY, true);
        DrawnPrograms.reset();
        assertFalse(DrawnPrograms.include(ENTITY), "a new engine");
    }
}
