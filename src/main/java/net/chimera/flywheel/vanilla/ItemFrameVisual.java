// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import com.mojang.blaze3d.vertex.PoseStack;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import net.chimera.flywheel.vanilla.GameModelMaterial.Program;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.ItemFrameRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Matrix4f;

/** An item frame and its item. The game draws one with a mod's item, or one {@link ItemModels} has no shape for. */
public final class ItemFrameVisual extends GameEntityVisual<ItemFrame> {
    private static final GameModelMaterial MATERIAL =
            new GameModelMaterial(SimpleMaterial.builder().mipmap(false), Program.ENTITY, null);
    private static final RendererReloadCache<ModelResourceLocation, Model> FRAMES =
            new RendererReloadCache<>(ItemFrameVisual::frame);
    private static final ModelResourceLocation PLAIN = ModelResourceLocation.vanilla("item_frame", "map=false");
    private static final ModelResourceLocation GLOWING = ModelResourceLocation.vanilla("glow_item_frame", "map=false");

    /** What decides where the instances stand and how they are lit, besides the item. */
    private record Look(Direction side, float pitch, float yaw, int turn, boolean invisible, int light) {
    }

    private final boolean glows;
    private final Model frameModel;
    private final TransformedInstance frame;
    private ItemStack stack = ItemStack.EMPTY;
    /** The stack last found to have no shape. */
    private ItemStack refused;
    /** Null while the frame is empty. */
    private TransformedInstance item;
    private Look look;

    public ItemFrameVisual(VisualizationContext context, ItemFrame entity, float partialTick) {
        super(context, entity, partialTick);
        glows = entity.getType() == EntityType.GLOW_ITEM_FRAME;
        frameModel = FRAMES.get(glows ? GLOWING : PLAIN);
        frame = instance(frameModel);
        drawsWith(frameModel);
        start(partialTick);
    }

    private static Model frame(ModelResourceLocation location) {
        BlockRenderDispatcher blocks = Minecraft.getInstance().getBlockRenderer();
        ModelRecorder recorder = new ModelRecorder();
        blocks.getModelRenderer().renderModel(new PoseStack().last(), recorder, null,
                blocks.getBlockModelShaper().getModelManager().getModel(location), 1, 1, 1, 0,
                OverlayTexture.NO_OVERLAY, ModelData.EMPTY, null);
        return recorder.model(MATERIAL);
    }

    @Override
    protected boolean update() {
        ItemStack now = entity.getItem();
        if (now == refused) return false;
        if (now != stack && !hold(now)) {
            refused = now;
            return false;
        }
        Look next = new Look(entity.getDirection(), entity.getXRot(), entity.getYRot(), entity.getRotation(),
                entity.isInvisible(), lightAt(entity.getPos()));
        if (next.equals(look)) return true;
        look = next;
        int block = LightTexture.block(look.light);
        int sky = LightTexture.sky(look.light);
        frame.light(glows ? LightTexture.pack(Math.max(ItemFrameRenderer.GLOW_FRAME_BRIGHTNESS, block), sky)
                : look.light).setChanged();
        if (item != null) item.light(glows ? LightTexture.FULL_BRIGHT : look.light).setChanged();
        frame.setVisible(!look.invisible && shown());
        moved();
        return true;
    }

    /** Puts {@code now} in the frame, or returns false when the game must draw it. */
    private boolean hold(ItemStack now) {
        ItemModels.Shape shape = null;
        if (!now.isEmpty()) {
            shape = vanilla(now) ? ItemModels.of(now, ItemDisplayContext.FIXED, level, entity.getId()) : null;
            if (shape == null) return false;
        }
        stack = now;
        look = null;
        if (item != null) item.delete();
        if (shape == null) {
            item = null;
            drawsWith(frameModel);
        } else {
            item = instance(shape.model());
            item.setVisible(shown());
            drawsWith(frameModel, shape.model());
        }
        return true;
    }

    /** Mods draw some of their own items in the frame themselves, a printed page say, by RenderItemInFrameEvent. */
    private static boolean vanilla(ItemStack stack) {
        return BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace()
                .equals(ResourceLocation.DEFAULT_NAMESPACE);
    }

    @Override
    protected void show(boolean shown) {
        frame.setVisible(shown && (look == null || !look.invisible));
        if (item != null) item.setVisible(shown);
    }

    @Override
    protected void place(Matrix4f place, float partialTick) {
        place.translate(look.side.getStepX() * 0.46875F, look.side.getStepY() * 0.46875F,
                        look.side.getStepZ() * 0.46875F)
                .rotateX(look.pitch * Mth.DEG_TO_RAD).rotateY((180 - look.yaw) * Mth.DEG_TO_RAD);
        if (item != null) {
            item.setTransform(place).translate(0, 0, look.invisible ? 0.5F : 0.4375F)
                    .rotateZDegrees(look.turn * 45).scale(0.5F).setChanged();
        }
        frame.setTransform(place).translate(-0.5F, -0.5F, -0.5F).setChanged();
    }

    /** The item's own name, when the crosshair is on the frame. */
    @Override
    protected boolean named(boolean aimedAt) {
        return aimedAt && entity.getItem().has(DataComponents.CUSTOM_NAME);
    }

    @Override
    protected void _delete() {
        super._delete();
        frame.delete();
        if (item != null) item.delete();
    }
}
