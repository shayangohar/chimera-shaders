// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.material.Material;
import java.util.EnumSet;
import java.util.Set;
import net.chimera.flywheel.vanilla.GameModelMaterial.Program;

/**
 * The programs whose instances draw, so that the game may leave entities to them. A pack's program leaves its first
 * draws out while it compiles, and the game draws the entity meanwhile. Written on the render thread.
 */
public final class DrawnPrograms {
    private static final Set<Program> DREW = EnumSet.noneOf(Program.class);
    private static final Set<Program> LEFT_OUT = EnumSet.noneOf(Program.class);
    /** Replaced, never changed, as visuals read it on workers. */
    private static volatile Set<Program> drawn = EnumSet.noneOf(Program.class);

    private DrawnPrograms() {
    }

    static boolean include(Set<Program> programs) {
        return drawn.containsAll(programs);
    }

    /** Notes whether a draw in {@code material} went through or was left out. */
    public static void note(Material material, boolean drew) {
        if (material instanceof GameModelMaterial game) (drew ? DREW : LEFT_OUT).add(game.program());
    }

    /** Takes in what was noted since the last call; a program with no draws stays as it was. */
    public static void settle() {
        Set<Program> next = EnumSet.copyOf(drawn);
        next.addAll(DREW);
        next.removeAll(LEFT_OUT);
        drawn = next;
        DREW.clear();
        LEFT_OUT.clear();
    }

    /** Forgets them all, as a new engine's programs have drawn nothing. */
    public static void reset() {
        DREW.clear();
        LEFT_OUT.clear();
        drawn = EnumSet.noneOf(Program.class);
    }
}
