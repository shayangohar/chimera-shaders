// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.chain;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.chimera.ChimeraMod;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;

/** Create's chain conveyor block entity, read by reflection so Chimera builds and runs without Create. */
final class ChainConveyors {
    private static final String CONVEYOR =
            "com.simibubi.create.content.kinetics.chainConveyor.ChainConveyorBlockEntity";

    /** One chain a conveyor draws: to the conveyor {@code offset} away, from {@code start} to {@code end}. */
    record Link(BlockPos offset, Vec3 start, Vec3 end, float length) {
    }

    private ChainConveyors() {
    }

    /** Whether Create's fields are where Chimera reads them; logged once when not. */
    static boolean readable() {
        return Handles.CONNECTIONS != null;
    }

    /**
     * The chains {@code conveyor} draws, as ChainConveyorRenderer.renderChains walks them; null while Create is
     * rewriting them, as a sync from the server does on the main thread while Flywheel's workers tick.
     */
    static List<Link> links(BlockEntity conveyor) {
        try {
            Set<?> connections = (Set<?>) Handles.CONNECTIONS.invoke(conveyor);
            Map<?, ?> stats = (Map<?, ?>) Handles.STATS.invoke(conveyor);
            if (connections == null || stats == null) return null;
            List<Link> links = new ArrayList<>();
            for (Object offset : connections.toArray()) {
                Object stat = stats.get(offset);
                if (stat == null) continue;
                links.add(new Link((BlockPos) offset, (Vec3) Handles.START.invoke(stat),
                        (Vec3) Handles.END.invoke(stat), (float) Handles.LENGTH.invoke(stat)));
            }
            return links;
        } catch (RuntimeException rewritten) {
            return null;
        } catch (Throwable failure) {
            throw new IllegalStateException("Create's chain conveyor could not be read", failure);
        }
    }

    /** The conveyor's rotation speed, which scrolls its chains. */
    static float speed(BlockEntity conveyor) {
        try {
            return (float) Handles.SPEED.invoke(conveyor);
        } catch (Throwable failure) {
            throw new IllegalStateException("Create's chain conveyor speed could not be read", failure);
        }
    }

    /** Looked up on first use, which only a chain conveyor's visual makes. */
    private static final class Handles {
        static final MethodHandle CONNECTIONS;
        static final MethodHandle STATS;
        static final MethodHandle START;
        static final MethodHandle END;
        static final MethodHandle LENGTH;
        static final MethodHandle SPEED;

        static {
            MethodHandle[] found = new MethodHandle[6];
            try {
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                Class<?> conveyor = Class.forName(CONVEYOR, true, ChainConveyors.class.getClassLoader());
                Class<?> stats = Class.forName(CONVEYOR + "$ConnectionStats", true, conveyor.getClassLoader());
                found[0] = lookup.findGetter(conveyor, "connections", Set.class).asType(
                        MethodType.methodType(Set.class, BlockEntity.class));
                found[1] = lookup.findGetter(conveyor, "connectionStats", Map.class).asType(
                        MethodType.methodType(Map.class, BlockEntity.class));
                found[2] = lookup.findVirtual(stats, "start", MethodType.methodType(Vec3.class)).asType(
                        MethodType.methodType(Vec3.class, Object.class));
                found[3] = lookup.findVirtual(stats, "end", MethodType.methodType(Vec3.class)).asType(
                        MethodType.methodType(Vec3.class, Object.class));
                found[4] = lookup.findVirtual(stats, "chainLength", MethodType.methodType(float.class)).asType(
                        MethodType.methodType(float.class, Object.class));
                found[5] = lookup.findVirtual(conveyor, "getSpeed", MethodType.methodType(float.class)).asType(
                        MethodType.methodType(float.class, BlockEntity.class));
            } catch (ReflectiveOperationException | LinkageError failure) {
                ChimeraMod.LOGGER.warn("[chimera] flywheel: Create's chain conveyor is not as Chimera reads it; "
                        + "its chains draw as Create draws them", failure);
                found = new MethodHandle[6];
            }
            CONNECTIONS = found[0];
            STATS = found[1];
            START = found[2];
            END = found[3];
            LENGTH = found[4];
            SPEED = found[5];
        }
    }
}
