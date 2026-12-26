// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.vertex.VertexFormat;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Supplier;
import net.chimera.render.shader.ExpectedDraws;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.chimera.shaderpack.BatchTerrainStage;
import net.chimera.shaderpack.ObjectMotionOutput;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.chimera.shaderpack.PackPipelines;
import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.vulkan.framebuffer.RenderPass;

/**
 * A pack's terrain or water program built, at its first use, to draw the block batches mods write themselves
 * (PackBatches). Render thread only.
 */
final class BatchProgram {
    private final LaneVariants variants;
    /** The types whose pipeline the driver has made. */
    private final Set<RenderType> made = Collections.newSetFromMap(new WeakHashMap<>());

    BatchProgram(LaneVariants variants) {
        this.variants = variants;
    }

    /** The build; null while it compiles, or when it does not build, which LaneVariants logs. */
    PackPipelines.RoutedPipeline built() {
        try {
            return variants.get(Stage.BATCH, Stage.BATCH, built -> built);
        } catch (RuntimeException unbuilt) {
            return null;
        }
    }

    /**
     * Whether a batch of {@code type} can draw in {@code window} without the frame waiting for the driver. The first
     * calls have a worker make what it needs. In a pack whose terrain draws in VulkanMod's own pass, writing only the
     * first image, the first batch does wait, as no worker may use that pass.
     */
    boolean ready(RenderType type, Supplier<RenderPass> window) {
        if (made.contains(type)) return true;
        PackPipelines.RoutedPipeline built = built();
        RenderPass opened = built == null ? null : window.get();
        if (opened == null || !ExpectedDraws.ready(built.pipeline(), type, opened)) return false;
        made.add(type);
        return true;
    }

    void cleanUp() {
        variants.cleanUp();
    }

    private enum Stage implements PackPipelines.VertexVariant {
        BATCH;

        @Override
        public VertexFormat format() {
            return ChimeraVertexFormats.EXTENDED_BLOCK;
        }

        @Override
        public ObjectMotionOutput.Stages stages(String boundVertex, String boundFragment, int firstBinding) {
            return new ObjectMotionOutput.Stages(BatchTerrainStage.of(boundVertex), boundFragment);
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            return program;
        }

        /** Nothing says which batch was which last frame, so DLSS takes them to stand still. */
        @Override
        public boolean writesMotion() {
            return false;
        }

        /** As the log names it. */
        @Override
        public String toString() {
            return "mods' block batches";
        }
    }
}
