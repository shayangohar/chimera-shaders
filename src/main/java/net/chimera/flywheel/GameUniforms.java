// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's FrameUniforms, FogUniforms, OptionsUniforms, PlayerUniforms and LevelUniforms,
// Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.shaders.FogShape;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.engine_room.flywheel.api.backend.RenderContext;
import net.minecraft.Util;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/** Fills an engine's uniform block from the game, once a frame, keeping what the "previous frame" uniforms need. */
final class GameUniforms {
    /** Flywheel's value for a fluid or block it has no number for. */
    private static final int UNKNOWN = -1;

    private final UniformBlock block;
    private final Matrix4f view = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private final Matrix4f viewProjection = new Matrix4f();
    private final Matrix4f viewPrev = new Matrix4f();
    private final Matrix4f projectionPrev = new Matrix4f();
    private final Matrix4f viewProjectionPrev = new Matrix4f();
    private final Matrix4f inverse = new Matrix4f();
    private final Vector3f cameraPos = new Vector3f();
    private final Vector3f cameraLook = new Vector3f();
    private float cameraPitch;
    private float cameraYaw;
    private boolean written;

    GameUniforms(UniformBlock block) {
        this.block = block;
    }

    /** {@code ticks} counts the client's ticks, as the level renderer does. */
    void write(RenderContext context, Vec3i renderOrigin, int ticks) {
        camera(context, renderOrigin);
        time(context.partialTick(), ticks);
        fog();
        options(Minecraft.getInstance().options);
        player(context.partialTick());
        level(context);
    }

    private void camera(RenderContext context, Vec3i origin) {
        if (written) previous();
        Camera camera = context.camera();
        Vec3 position = camera.getPosition();
        cameraPos.set((float) (position.x - origin.getX()), (float) (position.y - origin.getY()),
                (float) (position.z - origin.getZ()));
        // instances are placed against the render origin, not the camera
        view.set(context.modelView()).translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        projection.set(context.projection());
        viewProjection.set(context.viewProjection()).translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        cameraLook.set(camera.getLookVector());
        cameraPitch = camera.getXRot();
        cameraYaw = camera.getYRot();
        if (!written) previous();
        written = true;

        block.set(FlwUniform.VIEW, view);
        block.set(FlwUniform.VIEW_INVERSE, view.invert(inverse));
        block.set(FlwUniform.PROJECTION, projection);
        block.set(FlwUniform.PROJECTION_INVERSE, projection.invert(inverse));
        block.set(FlwUniform.VIEW_PROJECTION, viewProjection);
        block.set(FlwUniform.VIEW_PROJECTION_INVERSE, viewProjection.invert(inverse));
        block.setInts(FlwUniform.RENDER_ORIGIN, origin.getX(), origin.getY(), origin.getZ(), 0);
        block.set(FlwUniform.CAMERA_POS, cameraPos.x, cameraPos.y, cameraPos.z, 0);
        block.set(FlwUniform.CAMERA_LOOK, cameraLook.x, cameraLook.y, cameraLook.z, 0);
        block.set(FlwUniform.CAMERA_ROT, cameraPitch, cameraYaw);

        Window window = Minecraft.getInstance().getWindow();
        block.set(FlwUniform.VIEWPORT_SIZE, window.getWidth(), window.getHeight());
        block.set(FlwUniform.ASPECT_RATIO, (float) window.getWidth() / window.getHeight());
        // the game's own line width
        block.set(FlwUniform.DEFAULT_LINE_WIDTH, Math.max(2.5F, window.getWidth() / 1920.0F * 2.5F));
        block.set(FlwUniform.VIEW_DISTANCE, Minecraft.getInstance().gameRenderer.getDepthFar());
        if (camera.isInitialized()) {
            inside(camera.getEntity().level(), camera.getBlockPosition(), position, FlwUniform.CAMERA_IN_FLUID,
                    FlwUniform.CAMERA_IN_BLOCK);
        }
    }

    /** What is current becomes what the next frame calls previous. */
    private void previous() {
        block.set(FlwUniform.VIEW_PREV, viewPrev.set(view));
        block.set(FlwUniform.PROJECTION_PREV, projectionPrev.set(projection));
        block.set(FlwUniform.VIEW_PROJECTION_PREV, viewProjectionPrev.set(viewProjection));
        block.set(FlwUniform.CAMERA_POS_PREV, cameraPos.x, cameraPos.y, cameraPos.z, 0);
        block.set(FlwUniform.CAMERA_LOOK_PREV, cameraLook.x, cameraLook.y, cameraLook.z, 0);
        block.set(FlwUniform.CAMERA_ROT_PREV, cameraPitch, cameraYaw);
    }

    private void time(float partialTick, int ticks) {
        block.setInt(FlwUniform.TICKS, ticks);
        block.set(FlwUniform.PARTIAL_TICK, partialTick);
        block.set(FlwUniform.RENDER_TICKS, ticks + partialTick);
        block.set(FlwUniform.RENDER_SECONDS, (ticks + partialTick) / 20.0F);
        block.set(FlwUniform.SYSTEM_SECONDS, Util.getMillis() / 1000.0F);
        block.setInt(FlwUniform.SYSTEM_MILLIS, (int) (Util.getMillis() % Integer.MAX_VALUE));
    }

    private void fog() {
        float[] colour = RenderSystem.getShaderFogColor();
        block.set(FlwUniform.FOG_COLOR, colour[0], colour[1], colour[2], colour[3]);
        block.set(FlwUniform.FOG_RANGE, RenderSystem.getShaderFogStart(), RenderSystem.getShaderFogEnd());
        FogShape shape = RenderSystem.getShaderFogShape();
        block.setInt(FlwUniform.FOG_SHAPE, (shape == null ? FogShape.SPHERE : shape).getIndex());
    }

    private void options(Options options) {
        block.set(FlwUniform.BRIGHTNESS_OPTION, options.gamma().get().floatValue());
        block.setInt(FlwUniform.FOV_OPTION, options.fov().get());
        block.set(FlwUniform.DISTORTION_OPTION, options.screenEffectScale().get().floatValue());
        block.set(FlwUniform.GLINT_SPEED_OPTION, options.glintSpeed().get().floatValue());
        block.set(FlwUniform.GLINT_STRENGTH_OPTION, options.glintStrength().get().floatValue());
        block.setInt(FlwUniform.BIOME_BLEND_OPTION, options.biomeBlendRadius().get());
        block.setInt(FlwUniform.SMOOTH_LIGHTING_OPTION, flag(options.ambientOcclusion().get()));
        block.setInt(FlwUniform.VIEW_BOBBING_OPTION, flag(options.bobView().get()));
        block.setInt(FlwUniform.HIGH_CONTRAST_OPTION, flag(options.highContrast().get()));
        block.set(FlwUniform.TEXT_BACKGROUND_OPACITY_OPTION, options.textBackgroundOpacity().get().floatValue());
        block.setInt(FlwUniform.TEXT_BACKGROUND_FOR_CHAT_ONLY_OPTION, flag(options.backgroundForChatOnly().get()));
        block.set(FlwUniform.DARKNESS_PULSING_OPTION, options.darknessEffectScale().get().floatValue());
        block.set(FlwUniform.DAMAGE_TILT_OPTION, options.damageTiltStrength().get().floatValue());
        block.setInt(FlwUniform.HIDE_LIGHTNING_FLASHES_OPTION, flag(options.hideLightningFlash().get()));
    }

    private void player(float partialTick) {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) return;
        Vec3 eye = player.getEyePosition(partialTick);
        block.set(FlwUniform.EYE_POS, (float) eye.x, (float) eye.y, (float) eye.z, 0);
        PlayerInfo info = player.connection.getPlayerInfo(player.getUUID());
        team(info == null ? null : info.getTeam());
        ClientLevel level = player.clientLevel;
        float brightest = level.getMaxLightLevel();
        block.set(FlwUniform.EYE_BRIGHTNESS, level.getBrightness(LightLayer.BLOCK, player.blockPosition()) / brightest,
                level.getBrightness(LightLayer.SKY, player.blockPosition()) / brightest);
        int held = 0;
        for (InteractionHand hand : InteractionHand.values()) {
            if (player.getItemInHand(hand).getItem() instanceof BlockItem item) {
                held = Math.max(held, item.getBlock().defaultBlockState().getLightEmission(level,
                        player.blockPosition()));
            }
        }
        block.set(FlwUniform.HELD_LIGHT, held / 15.0F);
        Vec3 eyeNow = player.getEyePosition();
        inside(level, BlockPos.containing(eyeNow), eyeNow, FlwUniform.PLAYER_EYE_IN_FLUID,
                FlwUniform.PLAYER_EYE_IN_BLOCK);
        block.setInt(FlwUniform.PLAYER_CROUCHING, flag(player.isCrouching()));
        block.setInt(FlwUniform.PLAYER_SLEEPING, flag(player.isSleeping()));
        block.setInt(FlwUniform.PLAYER_SWIMMING, flag(player.isSwimming()));
        block.setInt(FlwUniform.PLAYER_FALL_FLYING, flag(player.isFallFlying()));
        block.setInt(FlwUniform.SHIFT_KEY_DOWN, flag(player.isShiftKeyDown()));
        block.setInt(FlwUniform.GAME_MODE, info == null ? 0 : info.getGameMode().getId());
    }

    /** A team's colour with alpha 1, white for a team without one, and alpha 0 for no team. */
    private void team(PlayerTeam team) {
        Integer colour = team == null ? null : team.getColor().getColor();
        if (colour == null) {
            block.set(FlwUniform.TEAM_COLOR, 1, 1, 1, team == null ? 0 : 1);
        } else {
            block.set(FlwUniform.TEAM_COLOR, (colour >> 16 & 0xFF) / 255.0F, (colour >> 8 & 0xFF) / 255.0F,
                    (colour & 0xFF) / 255.0F, 1);
        }
    }

    private void level(RenderContext context) {
        ClientLevel level = context.level();
        float partialTick = context.partialTick();
        Vec3 sky = level.getSkyColor(context.camera().getPosition(), partialTick);
        Vec3 cloud = level.getCloudColor(partialTick);
        block.set(FlwUniform.SKY_COLOR, (float) sky.x, (float) sky.y, (float) sky.z, 1);
        block.set(FlwUniform.CLOUD_COLOR, (float) cloud.x, (float) cloud.y, (float) cloud.z, 1);
        // the directions of the game's two entity lights, which VulkanMod keeps for its own shaders
        direction(FlwUniform.LIGHT0_DIRECTION, VRenderSystem.lightDirection0);
        direction(FlwUniform.LIGHT1_DIRECTION, VRenderSystem.lightDirection1);
        long day = level.getDayTime() / 24000L;
        block.setInt(FlwUniform.LEVEL_DAY, (int) (day % Integer.MAX_VALUE));
        block.set(FlwUniform.TIME_OF_DAY, (level.getDayTime() - day * 24000L) / 24000.0F);
        block.setInt(FlwUniform.LEVEL_HAS_SKY_LIGHT, flag(level.dimensionType().hasSkyLight()));
        block.set(FlwUniform.SUN_ANGLE, level.getSunAngle(partialTick));
        block.set(FlwUniform.MOON_BRIGHTNESS, level.getMoonBrightness());
        block.setInt(FlwUniform.MOON_PHASE, level.getMoonPhase());
        block.setInt(FlwUniform.IS_RAINING, flag(level.isRaining()));
        block.set(FlwUniform.RAIN_LEVEL, level.getRainLevel(partialTick));
        block.setInt(FlwUniform.IS_THUNDERING, flag(level.isThundering()));
        block.set(FlwUniform.THUNDER_LEVEL, level.getThunderLevel(partialTick));
        block.set(FlwUniform.SKY_DARKEN, level.getSkyDarken(partialTick));
        block.setInt(FlwUniform.CONSTANT_AMBIENT_LIGHT, flag(level.effects().constantAmbientLight()));
        block.setInt(FlwUniform.DIMENSION, dimension(level));
    }

    private void direction(FlwUniform uniform, MappedBuffer direction) {
        block.set(uniform, direction.getFloat(0), direction.getFloat(4), direction.getFloat(8), 0);
    }

    private static int dimension(Level level) {
        if (Level.OVERWORLD.equals(level.dimension())) return 0;
        if (Level.NETHER.equals(level.dimension())) return 1;
        return Level.END.equals(level.dimension()) ? 2 : UNKNOWN;
    }

    /** Writes Flywheel's numbers for the fluid and the block a point is in: 0 for none, 1 water, 2 lava. */
    private void inside(Level level, BlockPos pos, Vec3 point, FlwUniform fluidUniform, FlwUniform blockUniform) {
        FluidState fluid = level.getFluidState(pos);
        int in = 0;
        if (!fluid.isEmpty() && point.y < pos.getY() + fluid.getHeight(level, pos)) {
            in = fluid.is(FluidTags.WATER) ? 1 : fluid.is(FluidTags.LAVA) ? 2 : UNKNOWN;
        }
        block.setInt(fluidUniform, in);
        BlockState state = level.getBlockState(pos);
        // Flywheel reserves 1 for powder snow but writes 0 for it, as for air
        block.setInt(blockUniform, state.isAir() || state.is(Blocks.POWDER_SNOW) ? 0 : UNKNOWN);
    }

    private static int flag(boolean on) {
        return on ? 1 : 0;
    }
}
