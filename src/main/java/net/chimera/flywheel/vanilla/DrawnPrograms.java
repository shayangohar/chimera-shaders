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

    /** Notes whether a draw in {@code material} went through; one left out takes its program away at once. */
    public static void note(Material material, boolean drew) {
        if (!(material instanceof GameModelMaterial game)) return;
        (drew ? DREW : LEFT_OUT).add(game.program());
        if (drew || !drawn.contains(game.program())) return;
        Set<Program> next = EnumSet.copyOf(drawn);
        next.remove(game.program());
        drawn = next;
    }

    /** Adds the programs that left no draw out since the last call. */
    public static void settle() {
        DREW.removeAll(LEFT_OUT);
        if (!drawn.containsAll(DREW)) {
            Set<Program> next = EnumSet.copyOf(drawn);
            next.addAll(DREW);
            drawn = next;
        }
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
