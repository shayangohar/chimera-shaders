// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_FRAGMENT_BIT;
import static org.lwjgl.vulkan.VK10.VK_SHADER_STAGE_VERTEX_BIT;

import com.mojang.blaze3d.vertex.VertexFormat;
import dev.engine_room.flywheel.api.instance.InstanceType;
import java.util.List;
import net.chimera.flywheel.ShaderAssembly.Binding;
import net.chimera.render.LaneVariants;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.shaderpack.ObjectMotionOutput;
import net.chimera.shaderpack.PackDescriptorLayout;
import net.chimera.shaderpack.PackPipelines;
import net.minecraft.resources.ResourceLocation;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.shader.descriptor.UBO;

/**
 * A shader pack's program built for one kind of instance: the pack's program with Flywheel's vertex stage in front
 * of its own, a block-entity program's or, for block geometry, a terrain or water program's. A Colorwheel program
 * has Flywheel's fragment shaders in front of its fragment stage too.
 *
 * @param buffers the descriptors of the instanced stage's buffers, in {@link Binding}'s order
 */
record PackProgram(PackPipelines.RoutedPipeline built, List<UBO> buffers) {
    /**
     * What tells one build of a lane's program from another: the pack's own fragment stage does the rest, except in
     * a Colorwheel program, whose builds also differ by the material's fragment shader and cutout. Builds go when
     * Flywheel's shaders or settings change ({@link Programs#clear}).
     */
    record Kind(InstanceType<?> instance, ResourceLocation materialVertex, ResourceLocation light,
                ProgramKey.Context context, ResourceLocation materialFragment, ResourceLocation cutout,
                boolean layer) {
        static Kind of(ProgramKey key, boolean materialFragments, boolean layer) {
            return new Kind(key.instance(), key.materialVertex(), key.light(), key.context(),
                    materialFragments ? key.materialFragment() : null, materialFragments ? key.cutout() : null, layer);
        }
    }

    /** @param layer whether to draw only depth, a layer at a time (DepthLayers) */
    static void start(LaneVariants variants, Family lane, ProgramKey key, boolean layer) {
        Stage stage = new Stage(key, lane, layer);
        variants.start(stage.kind(), stage);
    }

    /**
     * {@code lane}'s program for {@code key}, or null while it compiles.
     *
     * @param layer whether to draw only depth, a layer at a time (DepthLayers)
     * @throws RuntimeException when the program does not build around the instanced stages
     */
    static PackProgram get(LaneVariants variants, Family lane, ProgramKey key, boolean layer) {
        Stage stage = new Stage(key, lane, layer);
        return variants.get(stage.kind(), stage,
                built -> new PackProgram(built, Programs.buffers(built.pipeline())));
    }

    /**
     * @param limit how many the device binds a draw, unsigned: one with no limit reports 0xFFFFFFFF
     * @throws IllegalStateException when that is fewer than {@code wanted}
     */
    static void checkStorageBuffers(int wanted, int limit) {
        if (Integer.compareUnsigned(wanted, limit) <= 0) return;
        throw new IllegalStateException("the device binds " + Integer.toUnsignedString(limit) + " storage buffers a "
                + "draw; the pack's program and the instances need " + wanted);
    }

    /** @param assembly the shaders as they were when the build was asked for, since a worker runs it */
    private record Stage(ProgramKey key, boolean terrain, boolean colorwheel, boolean layer, ShaderAssembly assembly)
            implements PackPipelines.VertexVariant {
        Stage(ProgramKey key, Family lane, boolean layer) {
            this(key, PackLanes.terrain(lane), lane.colorwheel() != null, layer, Programs.assembly());
        }

        Kind kind() {
            return Kind.of(key, colorwheel || layer, layer);
        }

        @Override
        public boolean depthOnly() {
            return layer;
        }

        /** As the log names it, such as "Colorwheel rotating.vert LEVEL". */
        @Override
        public String toString() {
            String instance = key.instance().vertexShader().getPath();
            return (layer ? "depth of " : "") + (colorwheel ? "Colorwheel " : "")
                    + instance.substring(instance.lastIndexOf('/') + 1) + " " + key.context();
        }

        @Override
        public VertexFormat format() {
            return MeshPool.FORMAT;
        }

        @Override
        public ObjectMotionOutput.Stages stages(String boundVertex, String boundFragment, int firstBinding) {
            if (layer) return assembly.packLayer(key, boundVertex, firstBinding);
            // the fragment stage takes the light and its occlusion per pixel, so separateAo stays out
            if (colorwheel) {
                return assembly.packColorwheel(key, boundVertex, PackPipelines.variantInput(boundFragment),
                        firstBinding, !ChimeraTerrainPipelines.directionalShadingDisabled());
            }
            if (!terrain) {
                return new ObjectMotionOutput.Stages(assembly.packVertex(key, boundVertex, firstBinding),
                        boundFragment);
            }
            String vertex = assembly.packTerrainVertex(key, boundVertex, firstBinding);
            return new ObjectMotionOutput.Stages(ChimeraTerrainPipelines.separateAoActive()
                    ? ChimeraTerrainPipelines.withSeparateAo(vertex) : vertex, boundFragment);
        }

        @Override
        public PackDescriptorLayout descriptors(PackDescriptorLayout program, int firstBinding) {
            int stages = colorwheel || layer ? VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT
                    : VK_SHADER_STAGE_VERTEX_BIT;
            PackDescriptorLayout layout = Programs.withInstanceBuffers(program, firstBinding, stages,
                    PackPipelines.drawsMotion() ? FlwUniform.MOTION_BYTES : FlwUniform.BYTES);
            checkStorageBuffers(layout.storageBuffers().size(),
                    DeviceManager.deviceProperties.limits().maxDescriptorSetStorageBuffersDynamic());
            return layer ? Programs.withLayerSamplers(layout, firstBinding) : layout;
        }
    }
}
