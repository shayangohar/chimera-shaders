// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visual.SectionTrackedVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.InstanceTypes;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.visual.AbstractBlockEntityVisual;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.function.Consumer;
import net.chimera.sable.SableMod;
import net.chimera.sable.ShipSky;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.joml.Matrix4f;

/** A block entity drawn as one instance of its whole model. */
abstract class WholeVisual<T extends BlockEntity> extends AbstractBlockEntityVisual<T> {
    private static final boolean SHIPS = SableMod.supported();
    protected final Matrix4f pose;
    protected TransformedInstance whole;
    protected int light;

    /** @param pose the model's place, from the block's corner */
    WholeVisual(VisualizationContext context, T blockEntity, float partialTick, Model model, Matrix4f pose) {
        super(context, blockEntity, partialTick);
        this.pose = new Matrix4f().translation(visualPos.getX(), visualPos.getY(), visualPos.getZ()).mul(pose);
        whole = instance(model);
    }

    protected final TransformedInstance instance(Model model) {
        TransformedInstance instance = instancerProvider().instancer(InstanceTypes.TRANSFORMED, model)
                .createInstance();
        instance.setTransform(pose).light(light).setChanged();
        return instance;
    }

    protected int light() {
        return computePackedLight();
    }

    /** The brighter of this block's light and {@code half}'s, as the game lights both halves of a double block. */
    protected final int lightWith(BlockPos half) {
        int own = computePackedLight();
        int others = LevelRenderer.getLightColor(level, half);
        if (SHIPS) others = ShipSky.reaching(half, others);
        return LightTexture.pack(Math.max(LightTexture.block(own), LightTexture.block(others)),
                Math.max(LightTexture.sky(own), LightTexture.sky(others)));
    }

    /** Asks for a light update when the light of {@code half} changes too. */
    protected final void trackWith(SectionTrackedVisual.SectionCollector collector, BlockPos half) {
        lightSections = collector;
        long own = SectionPos.asLong(pos);
        long others = SectionPos.asLong(half);
        collector.sections(own == others ? LongSet.of(own) : LongSet.of(own, others));
    }

    // synchronized, as Flywheel runs light updates beside the frame's
    @Override
    public synchronized void updateLight(float partialTick) {
        light = light();
        whole.light(light).setChanged();
    }

    @Override
    public void collectCrumblingInstances(Consumer<Instance> consumer) {
        consumer.accept(whole);
    }

    @Override
    protected void _delete() {
        whole.delete();
    }
}
