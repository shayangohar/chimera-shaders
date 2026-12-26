// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.chimera.shaderpack.BatchTerrainStage;
import net.chimera.shaderpack.ObjectMotionOutput;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.chimera.shaderpack.PackPipelines;

/** A pack's terrain or water program built to draw the block batches mods write themselves (PackBatches). */
enum BatchVariant implements PackPipelines.VertexVariant {
    INSTANCE;

    /** The build in {@code variants}; null while it compiles, or when it does not build, which LaneVariants logs. */
    static PackPipelines.RoutedPipeline get(LaneVariants variants) {
        try {
            return variants.get(INSTANCE, INSTANCE, built -> built);
        } catch (RuntimeException unbuilt) {
            return null;
        }
    }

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
