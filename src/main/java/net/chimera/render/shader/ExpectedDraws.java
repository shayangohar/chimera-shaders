// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.systems.RenderSystem;
import net.chimera.ChimeraMod;
import net.chimera.render.ChimeraHandRenderer;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderingPass;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.resources.ResourceLocation;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.framebuffer.RenderPass;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;

import java.util.EnumSet;
import java.util.List;

/**
 * Creates pipeline variants on workers. VulkanMod creates one inside the first draw with its state, which in a large
 * pack stalls that frame for about half a second. Those a level can meet at any moment, such as for its first name
 * tag, are made early; a draw that can be left out waits for its own ({@link #ready}).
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

    /** Where a draw's type picks its lane. */
    private enum Window {
        WORLD("the world"),
        SHADOW("shadow casters"),
        HAND("the hand"),
        TRANSLUCENT_HAND("translucent held blocks");

        private final String label;

        Window(String label) {
            this.label = label;
        }

        /** Null outside them all. */
        static Window open() {
            if (ChimeraEntityBridge.isShadowCasterPass()) return SHADOW;
            if (!ChimeraEntityBridge.routesWorldBuffers()) return null;
            if (!ChimeraHandRenderer.active()) return WORLD;
            return ChimeraHandRenderer.translucentPhase() ? TRANSLUCENT_HAND : HAND;
        }

        /** The first one's state, once cleared, leaves the depth and blend state other draws start from. */
        List<RenderType> types() {
            // the texture is not part of a variant
            ResourceLocation texture = ItemRenderer.ENCHANTED_GLINT_ENTITY;
            return switch (this) {
                case WORLD, SHADOW -> List.of(RenderType.text(texture), RenderType.textSeeThrough(texture),
                        RenderType.textBackground(), RenderType.textBackgroundSeeThrough(),
                        RenderType.entityCutoutNoCull(texture), RenderType.entityCutout(texture),
                        RenderType.entitySolid(texture), RenderType.entityTranslucent(texture),
                        RenderType.entityTranslucentCull(texture), RenderType.armorCutoutNoCull(texture),
                        RenderType.eyes(texture), RenderType.entityTranslucentEmissive(texture),
                        RenderType.energySwirl(texture, 0.0F, 0.0F), RenderType.armorEntityGlint(),
                        RenderType.entityGlintDirect(), RenderType.glint(), RenderType.leash(),
                        RenderType.lightning(), RenderType.lines(), RenderType.crumbling(texture),
                        // moving blocks, solid and cutout ones in the same state
                        RenderType.cutoutMipped(), RenderType.translucentMovingBlock());
                // a map, a flat item, a block, a shulker box, the arm's sleeve and enchantment glint
                case HAND -> List.of(RenderType.text(texture), RenderType.entityTranslucentCull(texture),
                        RenderType.entityCutout(texture), RenderType.entityCutoutNoCull(texture),
                        RenderType.entityTranslucent(texture), RenderType.glint());
                // the see-through part and the rest of a block with both, solid or cutout in the same state
                case TRANSLUCENT_HAND -> List.of(RenderType.entityTranslucentCull(texture),
                        RenderType.entityCutout(texture));
            };
        }
    }

    /** What a frame at 60 FPS could not absorb. */
    private static final long SLOW_NANOS = 16_000_000L;
    private static final EarlyVariants<Variant> EARLY = new EarlyVariants<>(Variant::create);
    /** What draws are waiting for, on workers of its own so that it does not queue behind the guesses. */
    private static final EarlyVariants<Variant> AWAITED = new EarlyVariants<>(Variant::create);
    private static final EnumSet<Window> REQUESTED = EnumSet.noneOf(Window.class);

    private ExpectedDraws() {}

    /** Requests the open window's variants, once per pack session. */
    public static void request(ChimeraMainPass pass) {
        Window open = Window.open();
        if (open == null || !REQUESTED.add(open)) return;
        int before = EARLY.outstanding();
        int texture = RenderSystem.getShaderTexture(0);
        for (RenderType type : open.types()) {
            type.setupRenderState();
            try {
                VRenderSystem.setPrimitiveTopology(type.mode());
                ChimeraEntityBridge.lanesFor(type).forEach((lane, pipeline) -> {
                    RenderPass bound = pass.laneRenderPass(lane);
                    // VulkanMod's own passes can be destroyed while a worker reads them
                    if (!(bound instanceof ChimeraRenderingPass)) return;
                    Variant variant = new Variant(pipeline, PipelineState.getCurrentPipelineState(bound));
                    if (!variant.exists()) EARLY.request(variant);
                });
            } finally {
                type.clearRenderState();
            }
        }
        RenderSystem.setShaderTexture(0, texture);
        ChimeraMod.LOGGER.debug("[chimera] {} pipeline variants requested early for {}",
                EARLY.outstanding() - before, open.label);
    }

    /**
     * Whether a draw with {@code pipeline} in the state now set has its variant. Until then a worker creates it, and
     * a caller that leaves the draw out keeps the frame from waiting.
     */
    public static boolean ready(GraphicsPipeline pipeline) {
        return ready(pipeline, Renderer.getInstance().getBoundRenderPass());
    }

    /** The same for a batch of {@code type} that is yet to start and will draw in {@code window}. */
    public static boolean ready(GraphicsPipeline pipeline, RenderType type, RenderPass window) {
        int texture = RenderSystem.getShaderTexture(0);
        type.setupRenderState();
        try {
            VRenderSystem.setPrimitiveTopology(type.mode());
            return ready(pipeline, window);
        } finally {
            type.clearRenderState();
            RenderSystem.setShaderTexture(0, texture);
        }
    }

    private static boolean ready(GraphicsPipeline pipeline, RenderPass window) {
        // the draw creates a variant for VulkanMod's own passes, as request does not
        if (!(window instanceof ChimeraRenderingPass)) return true;
        Variant variant = new Variant(pipeline, PipelineState.getCurrentPipelineState(window));
        return variant.exists() || AWAITED.ready(variant);
    }

    /** The early variant of {@code pipeline} for {@code state}, or null; a worker's own creation gets null. */
    public static Long take(GraphicsPipeline pipeline, PipelineState state) {
        if (!RenderSystem.isOnRenderThread()) return null;
        Variant variant = new Variant(pipeline, state);
        Long awaited = AWAITED.take(variant);
        return awaited != null ? awaited : EARLY.take(variant);
    }

    /** Logs a slow creation, whose thread tells whether a draw waited for it. */
    public static void noteCreated(GraphicsPipeline pipeline, long nanos) {
        if (nanos >= SLOW_NANOS) {
            ChimeraMod.LOGGER.debug("[chimera] pipeline variant of {} took {} ms", pipeline.name, nanos / 1_000_000);
        }
    }

    /** Must come before a pipeline the workers may be reading is destroyed. */
    public static void stop() {
        AWAITED.stop(Variant::keep);
        EARLY.stop(Variant::keep);
        REQUESTED.clear();
    }
}
