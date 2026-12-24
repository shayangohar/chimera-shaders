// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.visual.DynamicVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.visual.component.ShadowComponent;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.minecraft.client.renderer.block.model.ItemTransform;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** A stack lying in the world, in as many copies as the game shows of it, and its round shadow. */
public final class DroppedItemVisual extends GameEntityVisual<ItemEntity> {
    /** How far apart the copies of a flat item lie, before its model's scale. */
    private static final float FLAT_STEP = 0.09375F;
    /** How far copies stray. */
    private static final float SPREAD = 0.15F;
    /** ItemEntityRenderer's. */
    private static final float SHADOW_RADIUS = 0.15F;
    private static final float SHADOW_STRENGTH = 0.75F;
    private static final int SHADOW_DISTANCE = 16;

    private final ShadowComponent shadow;
    private final Matrix4f scratch = new Matrix4f();
    private ItemStack stack;
    /** The stack last found to have no shape. */
    private ItemStack refused;
    private TransformedInstance[] copies = {};
    private Vector3f[] offsets = {};
    private boolean bobs;
    private float lift;
    private int light = -1;

    public DroppedItemVisual(VisualizationContext context, ItemEntity entity, float partialTick) {
        super(context, entity, partialTick);
        shadow = new ShadowComponent(context, entity);
        start(partialTick);
    }

    @Override
    protected boolean update() {
        ItemStack now = entity.getItem();
        // Sable turns what stands on a ship with it
        if (now == refused || carried()) return false;
        // picking up a part of the stack shrinks it in place
        if (now != stack || amount(now.getCount()) != copies.length) {
            ItemModels.Shape shape = ItemModels.of(now, ItemDisplayContext.GROUND, level, entity.getId());
            if (shape == null) {
                refused = now;
                return false;
            }
            stack = now;
            lay(shape);
        }
        int lit = lightAt(BlockPos.containing(entity.getLightProbePosition(1)));
        if (lit != light) {
            light = lit;
            for (TransformedInstance copy : copies) copy.light(lit).setChanged();
        }
        return true;
    }

    /** Lays out the copies as ItemEntityRenderer does. */
    @SuppressWarnings("deprecation") // the renderer reads the scale there too
    private void lay(ItemModels.Shape shape) {
        for (TransformedInstance copy : copies) copy.delete();
        drawsWith(shape.model());
        int count = amount(stack.getCount());
        copies = new TransformedInstance[count];
        for (int i = 0; i < count; i++) {
            copies[i] = instance(shape.model());
            copies[i].setVisible(shown());
        }
        light = -1;
        ItemTransform transform = shape.baked().getTransforms().getTransform(ItemDisplayContext.GROUND);
        IClientItemExtensions item = IClientItemExtensions.of(stack);
        bobs = item.shouldBobAsEntity(stack);
        lift = 0.25F * transform.scale.y();
        offsets = offsets(count, shape.baked().isGui3d(), transform.scale.z(), item.shouldSpreadAsEntity(stack),
                RandomSource.create(ItemEntityRenderer.getSeedForItemStack(stack)));
    }

    /** How many copies the game shows of a stack. */
    static int amount(int count) {
        return count <= 1 ? 1 : count <= 16 ? 2 : count <= 32 ? 3 : count <= 48 ? 4 : 5;
    }

    static Vector3f[] offsets(int count, boolean solid, float depth, boolean spread, RandomSource random) {
        Vector3f[] offsets = new Vector3f[count];
        for (int i = 0; i < count; i++) {
            offsets[i] = new Vector3f(0, 0, solid ? 0 : (i - (count - 1) * 0.5F) * FLAT_STEP * depth);
            if (i == 0 || !spread) continue;
            float reach = solid ? SPREAD : SPREAD * 0.5F;
            offsets[i].add((random.nextFloat() * 2 - 1) * reach, (random.nextFloat() * 2 - 1) * reach,
                    solid ? (random.nextFloat() * 2 - 1) * reach : 0);
        }
        return offsets;
    }

    @Override
    public void beginFrame(DynamicVisual.Context context) {
        super.beginFrame(context);
        double distance = entity.distanceToSqr(context.camera().getPosition());
        boolean cast = claimed() && distance < SHADOW_DISTANCE * SHADOW_DISTANCE && !packCasts();
        shadow.radius(cast ? SHADOW_RADIUS : 0)
                .strength((float) (1 - distance / (SHADOW_DISTANCE * SHADOW_DISTANCE)) * SHADOW_STRENGTH)
                .beginFrame(context);
    }

    /** Whether the pack draws a shadow map, which takes the round shadow's place. */
    private static boolean packCasts() {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        return ChimeraRenderer.segmentsActive() && pass != null && pass.packShadowPassActive();
    }

    @Override
    protected boolean animated() {
        return true;
    }

    @Override
    protected void show(boolean shown) {
        for (TransformedInstance copy : copies) copy.setVisible(shown);
    }

    @Override
    protected void place(Matrix4f place, float partialTick) {
        float bob = bobs ? Mth.sin((entity.getAge() + partialTick) / 10 + entity.bobOffs) * 0.1F + 0.1F : 0;
        place.translate(0, bob + lift, 0).rotateY(entity.getSpin(partialTick));
        for (int i = 0; i < copies.length; i++) {
            copies[i].setTransform(place.translate(offsets[i], scratch)).setChanged();
        }
    }

    @Override
    protected void _delete() {
        super._delete();
        for (TransformedInstance copy : copies) copy.delete();
        shadow.delete();
    }
}
