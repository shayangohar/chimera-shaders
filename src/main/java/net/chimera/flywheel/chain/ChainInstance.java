// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.chain;

import dev.engine_room.flywheel.api.instance.InstanceHandle;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.layout.FloatRepr;
import dev.engine_room.flywheel.api.layout.LayoutBuilder;
import dev.engine_room.flywheel.lib.instance.AbstractInstance;
import dev.engine_room.flywheel.lib.instance.SimpleInstanceType;
import dev.engine_room.flywheel.lib.util.ExtraMemoryOps;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

/** One chain between two of Create's chain conveyors; its vertex shader builds and scrolls it as Create's renderer. */
public final class ChainInstance extends AbstractInstance {
    /** Byte offsets in the layout below, by Flywheel's rules: each element starts at a multiple of its number size. */
    public static final int LIGHT = 0;
    public static final int END_LIGHT = 4;
    public static final int POSE = 8;
    public static final int MIDDLE = 72;
    public static final int SPAN = 84;
    public static final int SCROLL = 88;
    public static final int BYTES = 92;

    public static final InstanceType<ChainInstance> TYPE = SimpleInstanceType.builder(ChainInstance::new)
            .layout(LayoutBuilder.create()
                    .vector("light", FloatRepr.UNSIGNED_SHORT, 2)
                    .vector("endLight", FloatRepr.UNSIGNED_SHORT, 2)
                    .matrix("pose", FloatRepr.FLOAT, 4)
                    .vector("middle", FloatRepr.FLOAT, 3)
                    .scalar("span", FloatRepr.FLOAT)
                    .scalar("scroll", FloatRepr.FLOAT)
                    .build())
            .writer((ptr, chain) -> {
                ExtraMemoryOps.put2x16(ptr + LIGHT, chain.light);
                ExtraMemoryOps.put2x16(ptr + END_LIGHT, chain.endLight);
                ExtraMemoryOps.putMatrix4f(ptr + POSE, chain.pose);
                ExtraMemoryOps.putVector3f(ptr + MIDDLE, chain.middle);
                MemoryUtil.memPutFloat(ptr + SPAN, chain.span);
                MemoryUtil.memPutFloat(ptr + SCROLL, chain.scroll);
            })
            .vertexShader(ResourceLocation.fromNamespaceAndPath("chimera", "instance/chain.vert"))
            .cullShader(ResourceLocation.fromNamespaceAndPath("chimera", "instance/cull/chain.glsl"))
            .build();

    /** From the unit chain, which runs up +Y from the origin, to where Create's renderer draws this one. */
    public final Matrix4f pose = new Matrix4f();
    /** Where Create measures the camera's distance from, to pick the far chain. */
    public final Vector3f middle = new Vector3f();
    /** Packed light at the starting conveyor and at the one it runs to. */
    public int light;
    public int endLight;
    /** The chain's length in blocks. */
    public float span;
    /** Texture turns per tick: the conveyor's speed over 360. */
    public float scroll;

    public ChainInstance(InstanceType<ChainInstance> type, InstanceHandle handle) {
        super(type, handle);
    }
}
