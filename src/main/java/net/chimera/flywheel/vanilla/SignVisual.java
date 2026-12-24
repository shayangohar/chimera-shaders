// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.blockentity.HangingSignRenderer.HangingSignModel;
import net.minecraft.client.renderer.blockentity.SignRenderer.SignModel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.CeilingHangingSignBlock;
import net.minecraft.world.level.block.SignBlock;
import net.minecraft.world.level.block.StandingSignBlock;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.WoodType;
import org.joml.Matrix4f;

/** A sign without its text, which the game goes on drawing. */
public final class SignVisual extends WholeVisual<SignBlockEntity> {
    private static final GameModelMaterial MATERIAL = new GameModelMaterial(SimpleMaterial.builder()
            .cutout(CutoutShaders.ONE_TENTH).texture(Sheets.SIGN_SHEET).mipmap(false).backfaceCulling(false));
    /** The vanilla renderer's scale. */
    private static final float SCALE = 2 / 3F;
    private static final RendererReloadCache<Sign, Model> SIGNS = new RendererReloadCache<>(sign -> {
        SignModel model = new SignModel(ModelRecorder.bake(ModelLayers.createSignModelName(sign.wood)));
        model.stick.visible = sign.standing;
        return new ModelRecorder().draw(model.root, Sheets.getSignMaterial(sign.wood)).model(MATERIAL);
    });
    private static final RendererReloadCache<HangingSign, Model> HANGING = new RendererReloadCache<>(sign -> {
        var model = new HangingSignModel(ModelRecorder.bake(ModelLayers.createHangingSignModelName(sign.wood)));
        model.plank.visible = sign.onWall;
        model.vChains.visible = sign.attached;
        model.normalChains.visible = !sign.attached;
        return new ModelRecorder().draw(model.root, Sheets.getHangingSignMaterial(sign.wood)).model(MATERIAL);
    });
    /** The signs whose boards are instances. */
    private static final Set<SignBlockEntity> DRAWN = ConcurrentHashMap.newKeySet();

    private record Sign(WoodType wood, boolean standing) {
    }

    /** @param attached whether its chains meet above it */
    private record HangingSign(WoodType wood, boolean onWall, boolean attached) {
    }

    private SignVisual(VisualizationContext context, SignBlockEntity sign, float partialTick, Model model,
                       Matrix4f pose) {
        super(context, sign, partialTick, model, pose);
        DRAWN.add(sign);
    }

    static SignVisual sign(VisualizationContext context, SignBlockEntity sign, float partialTick) {
        BlockState state = sign.getBlockState();
        boolean standing = state.getBlock() instanceof StandingSignBlock;
        Matrix4f pose = new Matrix4f().translation(0.5F, 0.75F * SCALE, 0.5F).rotateY(turn(state));
        if (!standing) pose.translate(0, -0.3125F, -0.4375F);
        return new SignVisual(context, sign, partialTick, SIGNS.get(new Sign(wood(state), standing)),
                pose.scale(SCALE, -SCALE, -SCALE));
    }

    static SignVisual hanging(VisualizationContext context, SignBlockEntity sign, float partialTick) {
        BlockState state = sign.getBlockState();
        boolean onWall = !(state.getBlock() instanceof CeilingHangingSignBlock);
        boolean attached = !onWall && state.getValue(CeilingHangingSignBlock.ATTACHED);
        Matrix4f pose = new Matrix4f().translation(0.5F, 0.9375F, 0.5F).rotateY(turn(state))
                .translate(0, -0.3125F, 0).scale(1, -1, -1);
        return new SignVisual(context, sign, partialTick,
                HANGING.get(new HangingSign(wood(state), onWall, attached)), pose);
    }

    private static WoodType wood(BlockState sign) {
        return SignBlock.getWoodType(sign.getBlock());
    }

    private static float turn(BlockState sign) {
        return -((SignBlock) sign.getBlock()).getYRotationDegrees(sign) * Mth.DEG_TO_RAD;
    }

    /** Whether the game's renderer is to leave out the board of {@code sign}. */
    public static boolean draws(SignBlockEntity sign) {
        // Simulated's contraption diagram turns visuals off while the game's renderers draw it
        return DRAWN.contains(sign) && VisualizationManager.supportsVisualization(sign.getLevel());
    }

    @Override
    protected void _delete() {
        DRAWN.remove(blockEntity);
        super._delete();
    }
}
