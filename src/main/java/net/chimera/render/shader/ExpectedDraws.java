// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.systems.RenderSystem;
import net.chimera.ChimeraMod;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderingPass;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.resources.ResourceLocation;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;

import java.util.List;

/**
 * Creates the pipeline variants of draws a level can meet at any moment, such as its first name tag, before it meets
 * them. VulkanMod creates a variant inside the first draw with its state, and in a large pack each stalls that frame
 * for about half a second.
 */
public final class ExpectedDraws {
    private record Variant(GraphicsPipeline pipeline, PipelineState state) {
        private PipelineSide.Holder holder() {
            return (PipelineSide.Holder) (Object) pipeline;
        }

        boolean exists() {
            return holder().chimera$holds(state);
        }

        long create() {
            return holder().chimera$create(state);
        }

        /** Moves the variant into its pipeline, which then destroys it with the rest. */
        void keep() {
            pipeline.getHandle(state);
        }
    }

    /** What a frame at 60 FPS could not absorb. */
    private static final long SLOW_NANOS = 16_000_000L;
    private static final EarlyVariants<Variant> EARLY = new EarlyVariants<>(Variant::create);
    private static boolean worldRequested;
    private static boolean shadowRequested;

    private ExpectedDraws() {}

    /** Text comes first, as clearing its state leaves the depth and blend state other draws start from. */
    private static List<RenderType> types() {
        // the texture is not part of a variant
        ResourceLocation texture = ItemRenderer.ENCHANTED_GLINT_ENTITY;
        return List.of(RenderType.text(texture), RenderType.textSeeThrough(texture), RenderType.textBackground(),
                RenderType.textBackgroundSeeThrough(), RenderType.entityCutoutNoCull(texture),
                RenderType.entityCutout(texture), RenderType.entitySolid(texture),
                RenderType.entityTranslucent(texture), RenderType.entityTranslucentCull(texture),
                RenderType.armorCutoutNoCull(texture), RenderType.eyes(texture),
                RenderType.entityTranslucentEmissive(texture), RenderType.energySwirl(texture, 0.0F, 0.0F),
                RenderType.armorEntityGlint(), RenderType.entityGlintDirect(), RenderType.glint(),
                RenderType.leash());
    }

    /** Requests the open pass's variants, the world's or the shadow casters', once per pack session. */
    public static void request(ChimeraMainPass pass) {
        boolean shadow = ChimeraEntityBridge.isShadowCasterPass();
        if (shadow ? shadowRequested : worldRequested || !ChimeraEntityBridge.routesWorldBuffers()) return;
        if (shadow) shadowRequested = true;
        else worldRequested = true;
        int before = EARLY.outstanding();
        int texture = RenderSystem.getShaderTexture(0);
        for (RenderType type : types()) {
            type.setupRenderState();
            try {
                VRenderSystem.setPrimitiveTopology(type.mode());
                ChimeraEntityBridge.lanesFor(type).forEach((lane, pipeline) -> {
                    RenderPass window = pass.laneRenderPass(lane);
                    // VulkanMod's own passes can be destroyed while a worker reads them
                    if (!(window instanceof ChimeraRenderingPass)) return;
                    Variant variant = new Variant(pipeline, PipelineState.getCurrentPipelineState(window));
                    if (!variant.exists()) EARLY.request(variant);
                });
            } finally {
                type.clearRenderState();
            }
        }
        RenderSystem.setShaderTexture(0, texture);
        ChimeraMod.LOGGER.debug("[chimera] {} pipeline variants requested early for {}",
                EARLY.outstanding() - before, shadow ? "shadow casters" : "the world");
    }

    /** The early variant of {@code pipeline} for {@code state}, or null; a worker's own creation gets null. */
    public static Long take(GraphicsPipeline pipeline, PipelineState state) {
        return RenderSystem.isOnRenderThread() ? EARLY.take(new Variant(pipeline, state)) : null;
    }

    /** Logs a slow creation, whose thread tells whether a draw waited for it. */
    public static void noteCreated(GraphicsPipeline pipeline, long nanos) {
        if (nanos >= SLOW_NANOS) {
            ChimeraMod.LOGGER.debug("[chimera] pipeline variant of {} took {} ms", pipeline.name, nanos / 1_000_000);
        }
    }

    /** Ends the workers, which must come before a pipeline they may be reading is destroyed. */
    public static void stop() {
        EARLY.stop(Variant::keep);
        worldRequested = false;
        shadowRequested = false;
    }
}
