// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.lib.instance.InstanceTypes;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import net.chimera.config.ChimeraConfig;
import net.chimera.flywheel.vanilla.GameModelMaterial;
import net.chimera.render.LoadWait;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.shader.ExpectedDraws;
import org.joml.Matrix4fc;

/**
 * Has what draws a pack's first chest, bed or sign made on workers before there is one, as ExpectedDraws does for what
 * the game draws itself. The game gives a block entity up as its section compiles, so unlike an entity it could not
 * stand in for one whose program is still to be made. Render thread only.
 */
final class FirstBlockEntities {
    /** The states their materials draw in: a chest culls its back faces, a sign does not. */
    static final List<Material> MATERIALS = List.of(new GameModelMaterial(SimpleMaterial.builder()),
            new GameModelMaterial(SimpleMaterial.builder().backfaceCulling(false)));

    /** Their program on one of the pack's lanes; one for them all, as textures and cutouts are no part of it. */
    interface Lane {
        /** Has a worker compile it, if none has. */
        void start();

        /**
         * Null while a worker compiles it.
         *
         * @throws RuntimeException when it does not build
         */
        PackProgram program();

        /** Has workers make the pipelines {@code program} draws {@code materials} with; false when it could not ask. */
        boolean expect(PackProgram program, List<Material> materials);
    }

    /** The lanes with nothing left to ask for. */
    private final Set<Family> done = EnumSet.noneOf(Family.class);

    /** Each frame a pack draws in, for the first of {@code lanes} it installed; {@code view} as PackLanes takes it. */
    void prepare(List<Family> lanes, Matrix4fc view) {
        if (!ChimeraConfig.get().flywheelBlockEntities()) return;
        for (Family lane : lanes) {
            if (!PackLanes.installed(lane)) continue;
            prepare(lane, new Installed(lane, view), LoadWait.GAME.left() > 0);
            return;
        }
    }

    /** {@code loading} while asking for a program would wait for it. */
    void prepare(Family family, Lane lane, boolean loading) {
        if (done.contains(family)) return;
        if (loading) {
            lane.start();
            return;
        }
        PackProgram program;
        try {
            program = lane.program();
        } catch (RuntimeException unbuilt) {
            // LaneVariants logged why, and a draw that needs it tells the player
            done.add(family);
            return;
        }
        if (program != null && lane.expect(program, MATERIALS)) done.add(family);
    }

    private record Installed(Family family, Matrix4fc view) implements Lane {
        private static final ProgramKey KEY = ProgramKey.of(InstanceTypes.TRANSFORMED, MATERIALS.get(0),
                ProgramKey.Context.LEVEL);

        @Override
        public void start() {
            PackLanes.start(family, KEY);
        }

        @Override
        public PackProgram program() {
            return PackLanes.program(family, KEY);
        }

        @Override
        public boolean expect(PackProgram program, List<Material> materials) {
            return PackLanes.inLane(program, view, MaterialState::triangles, () -> materials.forEach(material -> {
                MaterialState.apply(material);
                ExpectedDraws.ready(program.built().pipeline());
            }), MaterialState::reset);
        }
    }
}
