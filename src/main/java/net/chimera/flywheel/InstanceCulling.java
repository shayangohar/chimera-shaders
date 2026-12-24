// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.instance.InstanceType;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.chimera.render.ComputeKernel;
import net.chimera.render.GpuTimer;
import net.chimera.render.GrownBuffer;
import net.chimera.render.ShadowCullingFrustum;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static org.lwjgl.vulkan.VK10.VK_ACCESS_INDIRECT_COMMAND_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_READ_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_SHADER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_ACCESS_TRANSFER_WRITE_BIT;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_TRANSFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_PIPELINE_STAGE_VERTEX_SHADER_BIT;
import static org.lwjgl.vulkan.VK10.VK_WHOLE_SIZE;
import static org.lwjgl.vulkan.VK10.vkCmdDispatch;
import static org.lwjgl.vulkan.VK10.vkCmdFillBuffer;
import static org.lwjgl.vulkan.VK10.vkCmdPipelineBarrier;

/**
 * Culls a frame's instances on the GPU, as Flywheel's indirect backend does: each instance's bounding sphere is
 * tested against the camera's frustum and the shadow volume, and the instances each keeps are listed after the
 * instance data, for indirect draws that count them.
 */
final class InstanceCulling implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("chimera");
    static final int GROUP = 64;
    /** A VkDrawIndexedIndirectCommand, then its instancer's counter. */
    static final int COMMAND_WORDS = 8;
    static final int COMMAND_BYTES = COMMAND_WORDS * Integer.BYTES;
    /** Words per instancer record: the model's sphere, then base, count, embedding and list. */
    private static final int INSTANCER_WORDS = 8;
    private static final int SWEEP_PLANES = 16;
    private static final int VALUE_BYTES = (4 + SWEEP_PLANES + 3) * 16;
    /** Added to every sphere's radius, in blocks, as vanilla pads an entity's culling box; covers a pack's waving. */
    static final float MARGIN = 0.5F;
    /** How much wider than the view the frustum is, for DLSS's jitter and rounding at the edges. */
    private static final float VIEW_SLACK = 1.02F;
    private static final int[] CULL_BUFFERS = {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
        VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
        VK_DESCRIPTOR_TYPE_STORAGE_BUFFER};
    /** Copies each command's list size, from its counter, into its instance count. */
    static final String APPLY = """
            #version 460
            layout(local_size_x = 64) in;
            layout(std430, binding = 0) readonly buffer Counts { uint counts[]; };
            layout(std430, binding = 1) buffer Commands { uint commands[]; };
            layout(std140, binding = 2) uniform Values { uvec4 sizes; };
            void main() {
                uint command = gl_GlobalInvocationID.x;
                if (command >= sizes.x) return;
                commands[command * 8u + 1u] = counts[commands[command * 8u + 5u]];
            }
            """;

    /** Each type's cull pass; null for one that would not build, whose instances are never listed. */
    private final Map<InstanceType<?>, ComputeKernel> kernels = new HashMap<>();
    private ComputeKernel apply;
    private boolean applyTried;
    /** The jobs of each type laid out last, as its first job and count. */
    private final Map<InstanceType<?>, int[]> jobs = new LinkedHashMap<>();
    private int commands;

    /** Whether {@code type}'s instances can be culled, building its pass on first ask. */
    boolean culls(InstanceType<?> type) {
        if (applyKernel() == null) return false;
        // a type that failed stays null, so it is not tried again each frame
        if (!kernels.containsKey(type)) kernels.put(type, build(type));
        return kernels.get(type) != null;
    }

    private static ComputeKernel build(InstanceType<?> type) {
        try {
            String source = Programs.assembly().cull(type.layout(), type.cullShader());
            ComputeKernel kernel = ComputeKernel.create("chimera_cull_" + type.cullShader().getPath(), source,
                    CULL_BUFFERS, VALUE_BYTES);
            if (kernel == null) LOGGER.warn("[chimera] flywheel: no cull pass for {}", type.cullShader());
            return kernel;
        } catch (RuntimeException failure) {
            LOGGER.warn("[chimera] flywheel: no cull pass for {}: {}", type.cullShader(), failure.getMessage());
            return null;
        }
    }

    private ComputeKernel applyKernel() {
        if (!applyTried) {
            applyTried = true;
            apply = ComputeKernel.create("chimera_cull_apply", APPLY,
                    new int[] {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER}, 16);
        }
        return apply;
    }

    /** The words the lists take after the instance data: a main and a shadow list per drawing instancer. */
    static int listWords(Instancers instancers) {
        int words = 0;
        for (PackedInstancer<?> instancer : instancers.drawn()) words += 2 * instancer.packedCount();
        return words;
    }

    /** Writes the slot's instancer records, the jobs of each instancer whose type has a pass, and the commands. */
    void layOut(SlotData<GrownBuffer> slot, Instancers instancers) {
        List<PackedInstancer<?>> drawn = instancers.drawn();
        Map<InstanceType<?>, List<Integer>> byType = new LinkedHashMap<>();
        slot.cullInstancers.ensure(Math.max(16L, (long) drawn.size() * INSTANCER_WORDS * Integer.BYTES));
        slot.cullCounts.ensure(Math.max(16L, 2L * drawn.size() * Integer.BYTES));
        int list = instancers.instanceWords();
        long records = slot.cullInstancers.address();
        for (int index = 0; index < drawn.size(); index++) {
            PackedInstancer<?> instancer = drawn.get(index);
            instancer.cullIndex = index;
            instancer.list = list;
            Vector4fc sphere = instancer.key.model().boundingSphere();
            long at = records + (long) index * INSTANCER_WORDS * Integer.BYTES;
            MemoryUtil.memPutFloat(at, sphere.x());
            MemoryUtil.memPutFloat(at + 4, sphere.y());
            MemoryUtil.memPutFloat(at + 8, sphere.z());
            MemoryUtil.memPutFloat(at + 12, sphere.w());
            MemoryUtil.memPutInt(at + 16, instancer.base);
            MemoryUtil.memPutInt(at + 20, instancer.packedCount());
            Embedding embedding = instancer.key.embedding();
            MemoryUtil.memPutInt(at + 24, embedding == null ? 0 : embedding.matrixIndex + 1);
            MemoryUtil.memPutInt(at + 28, list);
            list += 2 * instancer.packedCount();
            instancer.culled = culls(instancer.key.type());
            if (instancer.culled) byType.computeIfAbsent(instancer.key.type(), t -> new ArrayList<>()).add(index);
        }
        slot.cullInstancers.wrote(0, (long) drawn.size() * INSTANCER_WORDS * Integer.BYTES);
        writeJobs(slot, drawn, byType);
        writeCommands(slot, instancers.draws());
    }

    /** One job per {@link #GROUP} instances of each instancer, those of one type together. */
    private void writeJobs(SlotData<GrownBuffer> slot, List<PackedInstancer<?>> drawn,
                           Map<InstanceType<?>, List<Integer>> byType) {
        jobs.clear();
        int total = 0;
        for (List<Integer> instancers : byType.values()) {
            for (int index : instancers) total += groups(drawn.get(index).packedCount());
        }
        slot.cullJobs.ensure(Math.max(16L, total * 2L * Integer.BYTES));
        long at = slot.cullJobs.address();
        int job = 0;
        for (Map.Entry<InstanceType<?>, List<Integer>> type : byType.entrySet()) {
            int first = job;
            for (int index : type.getValue()) {
                for (int start = 0; start < drawn.get(index).packedCount(); start += GROUP) {
                    MemoryUtil.memPutInt(at + job * 8L, index);
                    MemoryUtil.memPutInt(at + job * 8L + 4, start);
                    job++;
                }
            }
            jobs.put(type.getKey(), new int[] {first, job - first});
        }
        slot.cullJobs.wrote(0, job * 8L);
    }

    private static int groups(int instances) {
        return (instances + GROUP - 1) / GROUP;
    }

    /** The main view's commands, then the shadow pass's, one per draw; instance counts come from the GPU. */
    private void writeCommands(SlotData<GrownBuffer> slot, List<InstancedDraw> draws) {
        commands = 2 * draws.size();
        slot.drawCommands.ensure(Math.max(COMMAND_BYTES, (long) commands * COMMAND_BYTES));
        long at = slot.drawCommands.address();
        for (int index = 0; index < draws.size(); index++) {
            InstancedDraw draw = draws.get(index);
            PackedInstancer<?> instancer = draw.instancer;
            command(at + (long) index * COMMAND_BYTES, draw, instancer.list, 2 * instancer.cullIndex);
            command(at + (long) (draws.size() + index) * COMMAND_BYTES, draw,
                    instancer.list + instancer.packedCount(), 2 * instancer.cullIndex + 1);
        }
        slot.drawCommands.wrote(0, (long) commands * COMMAND_BYTES);
    }

    private static void command(long at, InstancedDraw draw, int firstInstance, int counter) {
        MemoryUtil.memPutInt(at, draw.mesh.mesh.indexCount());
        MemoryUtil.memPutInt(at + 4, 0);
        MemoryUtil.memPutInt(at + 8, draw.mesh.firstIndex());
        MemoryUtil.memPutInt(at + 12, draw.mesh.baseVertex());
        MemoryUtil.memPutInt(at + 16, firstInstance);
        MemoryUtil.memPutInt(at + 20, counter);
        MemoryUtil.memPutInt(at + 24, 0);
        MemoryUtil.memPutInt(at + 28, 0);
    }

    /** Where the main view's command for draw {@code index} lies, or the shadow pass's. */
    long commandOffset(int index, boolean shadow) {
        return (long) (shadow ? commands / 2 + index : index) * COMMAND_BYTES;
    }

    /**
     * Records the pass over the slot as laid out, outside any render pass: the counters cleared, each type's
     * instances tested, the counts copied into the commands, and the lists and commands made visible to the draws.
     */
    void record(VkCommandBuffer commandBuffer, SlotData<GrownBuffer> slot, FlywheelEngine.Frame frame,
                ShadowCullingFrustum volume) {
        if (jobs.isEmpty() || apply == null) return;
        GpuTimer.push("instance cull");
        try (MemoryStack stack = MemoryStack.stackPush()) {
            vkCmdFillBuffer(commandBuffer, slot.cullCounts.buffer().getId(), 0, VK_WHOLE_SIZE, 0);
            barrier(commandBuffer, stack, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_ACCESS_TRANSFER_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            Vec3 camera = frame.context().camera().getPosition();
            Vec3i origin = frame.renderOrigin();
            float x = (float) (camera.x - origin.getX());
            float y = (float) (camera.y - origin.getY());
            float z = (float) (camera.z - origin.getZ());
            Vector4f[] planes = viewPlanes(new Matrix4f(frame.context().viewProjection()).translate(-x, -y, -z));
            for (Map.Entry<InstanceType<?>, int[]> type : jobs.entrySet()) {
                ComputeKernel kernel = kernels.get(type.getKey());
                ComputeKernel.FrameSlot frameSlot = kernel.currentFrame();
                bindBuffers(kernel, frameSlot, slot);
                int[] range = type.getValue();
                kernel.bind(commandBuffer, stack, frameSlot,
                        values -> writeValues(values, planes, x, y, z, volume, range[0]));
                vkCmdDispatch(commandBuffer, range[1], 1, 1);
            }
            barrier(commandBuffer, stack, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_READ_BIT | VK_ACCESS_SHADER_WRITE_BIT);
            ComputeKernel.FrameSlot frameSlot = apply.currentFrame();
            apply.writeBuffer(frameSlot, 0, slot.cullCounts.buffer().getId(), VK_WHOLE_SIZE);
            apply.writeBuffer(frameSlot, 1, slot.drawCommands.buffer().getId(), VK_WHOLE_SIZE);
            apply.bind(commandBuffer, stack, frameSlot, values -> values.putInt(0, commands));
            vkCmdDispatch(commandBuffer, groups(commands), 1, 1);
            barrier(commandBuffer, stack, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_ACCESS_SHADER_WRITE_BIT,
                    VK_PIPELINE_STAGE_DRAW_INDIRECT_BIT | VK_PIPELINE_STAGE_VERTEX_SHADER_BIT,
                    VK_ACCESS_INDIRECT_COMMAND_READ_BIT | VK_ACCESS_SHADER_READ_BIT);
        } finally {
            GpuTimer.pop("instance cull");
        }
    }

    private static void bindBuffers(ComputeKernel kernel, ComputeKernel.FrameSlot frameSlot,
                                    SlotData<GrownBuffer> slot) {
        long instances = slot.instances.buffer().getId();
        kernel.writeBuffer(frameSlot, 0, instances, VK_WHOLE_SIZE);
        kernel.writeBuffer(frameSlot, 1, slot.embeddings.buffer().getId(), VK_WHOLE_SIZE);
        kernel.writeBuffer(frameSlot, 2, slot.cullJobs.buffer().getId(), VK_WHOLE_SIZE);
        kernel.writeBuffer(frameSlot, 3, slot.cullInstancers.buffer().getId(), VK_WHOLE_SIZE);
        kernel.writeBuffer(frameSlot, 4, instances, VK_WHOLE_SIZE);
        kernel.writeBuffer(frameSlot, 5, slot.cullCounts.buffer().getId(), VK_WHOLE_SIZE);
    }

    /** The four side planes, a sliver wider than the view; VulkanMod's far plane is infinite, so it has none. */
    static Vector4f[] viewPlanes(Matrix4f viewProjection) {
        Matrix4f wide = new Matrix4f().scaling(1.0F / VIEW_SLACK, 1.0F / VIEW_SLACK, 1.0F).mul(viewProjection);
        Vector4f[] planes = new Vector4f[4];
        int[] sides = {Matrix4f.PLANE_NX, Matrix4f.PLANE_PX, Matrix4f.PLANE_NY, Matrix4f.PLANE_PY};
        for (int index = 0; index < planes.length; index++) planes[index] = wide.frustumPlane(sides[index],
                new Vector4f());
        return planes;
    }

    /** The values block of cull_api.glsl. */
    static void writeValues(ByteBuffer values, Vector4f[] planes, float x, float y, float z,
                            ShadowCullingFrustum volume, int firstJob) {
        for (int index = 0; index < planes.length; index++) planes[index].get(index * 16, values);
        List<Vector4fc> sweep = volume.sweep();
        boolean fits = sweep.size() <= SWEEP_PLANES;
        for (int index = 0; fits && index < sweep.size(); index++) sweep.get(index).get(64 + index * 16, values);
        int after = 64 + SWEEP_PLANES * 16;
        values.putFloat(after, x).putFloat(after + 4, y).putFloat(after + 8, z).putFloat(after + 12, MARGIN);
        double outer = volume.outerHalfSize();
        values.putFloat(after + 16, Double.isInfinite(outer) ? Float.MAX_VALUE : (float) outer);
        values.putFloat(after + 20, (float) Math.max(0.0, volume.safeZoneHalfSize()));
        values.putInt(after + 32, fits ? sweep.size() : 0);
        values.putInt(after + 36, volume.safeZoneHalfSize() >= 0.0 ? 1 : 0);
        values.putInt(after + 40, fits ? 1 : 0);
        values.putInt(after + 44, firstJob);
    }

    private static void barrier(VkCommandBuffer commandBuffer, MemoryStack stack, int sourceStage, int sourceAccess,
                                int destinationStage, int destinationAccess) {
        VkMemoryBarrier.Buffer memory = VkMemoryBarrier.calloc(1, stack).sType$Default()
                .srcAccessMask(sourceAccess).dstAccessMask(destinationAccess);
        vkCmdPipelineBarrier(commandBuffer, sourceStage, destinationStage, 0, memory, null, null);
    }

    @Override
    public void close() {
        kernels.values().forEach(kernel -> {
            if (kernel != null) kernel.close();
        });
        kernels.clear();
        if (apply != null) apply.close();
        apply = null;
        applyTried = false;
        jobs.clear();
    }
}
