// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import com.mojang.math.Axis;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visual.DynamicVisual;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import dev.engine_room.flywheel.lib.visual.SimpleDynamicVisual;
import java.util.Optional;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.resources.model.Material;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity.WobbleStyle;
import net.minecraft.world.level.block.entity.DecoratedPotPatterns;
import net.minecraft.world.level.block.entity.PotDecorations;
import org.joml.Matrix4f;

/** A decorated pot, one model for each set of sherds. */
public final class PotVisual extends WholeVisual<DecoratedPotBlockEntity> implements SimpleDynamicVisual {
    private static final GameModelMaterial MATERIAL =
            new GameModelMaterial(SimpleMaterial.builder().texture(Sheets.DECORATED_POT_SHEET).mipmap(false));
    private static final RendererReloadCache<PotDecorations, Model> MODELS = new RendererReloadCache<>(sherds -> {
        ModelPart sides = ModelRecorder.bake(ModelLayers.DECORATED_POT_SIDES);
        return new ModelRecorder()
                .draw(ModelRecorder.bake(ModelLayers.DECORATED_POT_BASE), Sheets.DECORATED_POT_BASE)
                .draw(sides.getChild("front"), side(sherds.front())).draw(sides.getChild("back"), side(sherds.back()))
                .draw(sides.getChild("left"), side(sherds.left())).draw(sides.getChild("right"), side(sherds.right()))
                .model(MATERIAL);
    });
    private PotDecorations sherds;
    private boolean wobbling;

    public PotVisual(VisualizationContext context, DecoratedPotBlockEntity pot, float partialTick) {
        this(context, pot, partialTick, pot.getDecorations());
    }

    private PotVisual(VisualizationContext context, DecoratedPotBlockEntity pot, float partialTick,
                      PotDecorations sherds) {
        super(context, pot, partialTick, MODELS.get(sherds), new Matrix4f().translation(0.5F, 0, 0.5F)
                .rotateY((180 - pot.getDirection().toYRot()) * Mth.DEG_TO_RAD).translate(-0.5F, 0, -0.5F));
        this.sherds = sherds;
    }

    private static Material side(Optional<Item> sherd) {
        Material pattern = sherd.map(DecoratedPotPatterns::getPatternFromItem).map(Sheets::getDecoratedPotMaterial)
                .orElse(null);
        return pattern == null ? Sheets.DECORATED_POT_SIDE : pattern;
    }

    @Override
    public void beginFrame(DynamicVisual.Context context) {
        // the server sends them apart from the block, and Flywheel is not told
        if (blockEntity.getDecorations() != sherds) decorate(blockEntity.getDecorations());
        WobbleStyle style = blockEntity.lastWobbleStyle;
        float through = style == null ? -1
                : (level.getGameTime() - blockEntity.wobbleStartedAtTick + context.partialTick()) / style.duration;
        boolean now = through >= 0 && through <= 1;
        if (now || wobbling) place(now ? wobble(style, through) : pose);
        wobbling = now;
    }

    private synchronized void decorate(PotDecorations now) {
        sherds = now;
        whole.delete();
        whole = instance(MODELS.get(now));
    }

    private synchronized void place(Matrix4f at) {
        whole.setTransform(at).setChanged();
    }

    /** The pose vanilla's renderer gives a pot {@code through} its wobble, from 0 to 1. */
    private Matrix4f wobble(WobbleStyle style, float through) {
        Matrix4f at = new Matrix4f(pose);
        if (style == WobbleStyle.POSITIVE) {
            float turn = through * Mth.TWO_PI;
            float tilt = -1.5F * (Mth.cos(turn) + 0.5F) * Mth.sin(turn / 2);
            return at.rotateAround(Axis.XP.rotation(tilt / 64), 0.5F, 0, 0.5F)
                    .rotateAround(Axis.ZP.rotation(Mth.sin(turn) / 64), 0.5F, 0, 0.5F);
        }
        float swing = Mth.sin(-through * 3 * Mth.PI) * 0.125F;
        return at.rotateAround(Axis.YP.rotation(swing * (1 - through)), 0.5F, 0, 0.5F);
    }
}
