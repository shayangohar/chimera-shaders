// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.visual.DynamicVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.model.part.InstanceTree;
import dev.engine_room.flywheel.lib.visual.SimpleDynamicVisual;
import java.util.function.Consumer;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.joml.Matrix4f;

/**
 * A block entity whose parts seldom move: one instance while they rest, and one a part while they move. It asks
 * neither how far the camera is nor whether it sees the block, which is stored far from where it shows on a ship.
 */
abstract class RestingVisual<T extends BlockEntity> extends WholeVisual<T> implements SimpleDynamicVisual {
    private final RestingModel model;
    /** Null while the parts rest. */
    private InstanceTree parts;
    private float moved;

    RestingVisual(VisualizationContext context, T blockEntity, float partialTick, RestingModel model, Matrix4f pose) {
        super(context, blockEntity, partialTick, model.whole(), pose);
        this.model = model;
    }

    /** How far the parts are from rest, 0 being at rest. */
    protected abstract float moved(float partialTick);

    /** Moves {@code parts} to {@code moved}. */
    protected abstract void move(InstanceTree parts, float moved);

    @Override
    public void beginFrame(DynamicVisual.Context context) {
        float now = moved(context.partialTick());
        if (now != moved) show(now);
    }

    private synchronized void show(float now) {
        moved = now;
        if (now == 0) {
            parts.delete();
            parts = null;
            whole.setVisible(true);
            return;
        }
        boolean apart = parts != null;
        if (!apart) {
            parts = InstanceTree.create(instancerProvider(), model.parts());
            parts.traverse(part -> part.light(light));
            whole.setVisible(false);
        }
        move(parts, now);
        parts.propagateAnimation(pose, !apart);
    }

    @Override
    public synchronized void updateLight(float partialTick) {
        super.updateLight(partialTick);
        if (parts != null) parts.traverse(part -> part.light(light).setChanged());
    }

    @Override
    public void collectCrumblingInstances(Consumer<Instance> consumer) {
        if (parts == null) super.collectCrumblingInstances(consumer);
        else parts.traverse(consumer);
    }

    @Override
    protected void _delete() {
        super._delete();
        if (parts != null) parts.delete();
    }
}
