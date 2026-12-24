// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
import static org.lwjgl.vulkan.VK10.VK_QUEUE_COMPUTE_BIT;

import dev.engine_room.flywheel.api.layout.Layout;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.shaderpack.ShadowCullingPlan.Culler;
import net.chimera.shaderpack.ShadowCullingPlan.Mode;
import net.chimera.testing.GpuCompute;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import net.minecraft.resources.ResourceLocation;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

/** The cull pass on a GPU, with Flywheel's own bounds for transformed instances, against the same tests on the CPU. */
final class InstanceCullingTest {
    private static final int PER_INSTANCER = 150;
    /** The model's sphere: a block's. */
    private static final Vector4f SPHERE = new Vector4f(0.5F, 0.5F, 0.5F, 0.87F);
    /** Instances this close to a plane may fall either way in float. */
    private static final float EDGE = 1e-3F;

    /** Instances scattered round a turned camera, half of them on a moving structure. */
    private record Scene(Vector3f camera, Vector4f[] planes, ShadowCullingFrustum volume, Matrix4f embedding,
                         Matrix4f[] poses) {
        static Scene of() {
            Matrix4f rotation = new Matrix4f().rotateX(0.3F).rotateY(-0.8F);
            Matrix4f projection = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0F / 9.0F, 0.05F,
                    1000.0F);
            Vector3f camera = new Vector3f(12.5F, 70.25F, -30.75F);
            Matrix4f viewProjection = new Matrix4f(projection).mul(rotation).translate(-camera.x, -camera.y,
                    -camera.z);
            ShadowCullingFrustum volume = new ShadowCullingFrustum(new Culler(Mode.ADVANCED, 96.0, 0.0),
                    new Matrix4f(projection).mul(rotation), new Vector3f(0.3F, 0.8F, -0.5F).normalize());
            Random random = new Random(1394);
            Matrix4f[] poses = new Matrix4f[2 * PER_INSTANCER];
            for (int index = 0; index < poses.length; index++) {
                poses[index] = new Matrix4f().translation(camera.x + (random.nextFloat() - 0.5F) * 300.0F,
                        camera.y + (random.nextFloat() - 0.5F) * 120.0F,
                        camera.z + (random.nextFloat() - 0.5F) * 300.0F).scale(0.5F + random.nextFloat() * 2.5F);
            }
            return new Scene(camera, InstanceCulling.viewPlanes(viewProjection), volume,
                    new Matrix4f().translation(40.0F, -5.0F, 10.0F).rotateY(1.2F), poses);
        }

        /** Where instance {@code index} of {@code instancer} stands, its structure's move included. */
        Matrix4f placed(int instancer, int index) {
            Matrix4f pose = new Matrix4f(poses[instancer * PER_INSTANCER + index]);
            return instancer == 1 ? new Matrix4f(embedding).mul(pose) : pose;
        }
    }

    @Test
    void theListsHoldWhatTheViewAndTheShadowVolumeKeep() throws IOException {
        HeadlessVulkan.assumeEnabled();
        String create = System.getProperty("chimera.create.jar", "");
        assumeTrue(!create.isBlank(), "needs -Pchimera.create.jar");
        ModShaders files = new ModShaders();
        try (InputStream jar = Files.newInputStream(Path.of(create))) {
            files.add(jar);
        }
        Layout layout = ShaderAssemblyTest.shippedTypes().get(0).layout();
        String glsl = new ShaderAssembly(new ShaderSources(files)).cull(layout,
                ResourceLocation.fromNamespaceAndPath("flywheel", "instance/cull/transformed.glsl"));
        int words = (layout.byteSize() + 3) / 4;
        int listStart = 2 * PER_INSTANCER * words;
        Scene scene = Scene.of();
        ByteBuffer code = GlslCompiler.compile("instance cull", glsl, Shaderc.shaderc_glsl_compute_shader,
                GlslCompiler.Settings.OPTIMIZED);
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera instance cull test",
                VK_QUEUE_COMPUTE_BIT);
             GpuCompute cull = new GpuCompute(gpu, code, storage(6, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER));
             HostBuffer instances = buffer(gpu, (listStart + 4L * PER_INSTANCER) * 4);
             HostBuffer embeddings = buffer(gpu, 2 * Embeddings.MATRIX_BYTES);
             HostBuffer jobs = buffer(gpu, 6 * 8);
             HostBuffer instancers = buffer(gpu, 2 * 32);
             HostBuffer counts = buffer(gpu, 4 * 4);
             HostBuffer values = new HostBuffer(gpu, 368, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT)) {
            MemoryUtil.memFree(code);
            int pose = layout.asMap().get("pose").byteOffset();
            for (int index = 0; index < scene.poses().length; index++) {
                scene.poses()[index].get(index * words * 4 + pose, instances.mapped);
            }
            // in the second slot, as the first is never handed out
            scene.embedding().get(Embeddings.MATRIX_BYTES, embeddings.mapped);
            for (int instancer = 0; instancer < 2; instancer++) {
                int at = instancer * 32;
                SPHERE.get(at, instancers.mapped);
                instancers.mapped.putInt(at + 16, instancer * PER_INSTANCER * words)
                        .putInt(at + 20, PER_INSTANCER).putInt(at + 24, instancer * 2)
                        .putInt(at + 28, listStart + instancer * 2 * PER_INSTANCER);
                for (int group = 0; group < 3; group++) {
                    jobs.mapped.putInt((instancer * 3 + group) * 8, instancer)
                            .putInt((instancer * 3 + group) * 8 + 4, group * InstanceCulling.GROUP);
                }
            }
            Vector3f camera = scene.camera();
            InstanceCulling.writeValues(values.mapped, scene.planes(), camera.x, camera.y, camera.z, scene.volume(),
                    0);
            HostBuffer[] bound = {instances, embeddings, jobs, instancers, instances, counts, values};
            for (int binding = 0; binding < bound.length; binding++) cull.writeBuffer(binding, bound[binding]);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                cull.dispatch(command, 6, 1);
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
            int kept = check(scene, 0, instances.mapped, counts.mapped, listStart)
                    + check(scene, 1, instances.mapped, counts.mapped, listStart);
            assertTrue(kept > 10 && kept < 2 * PER_INSTANCER - 10, "some in view and some out: " + kept);
        }
    }

    @Test
    void theCountPassGivesEachCommandItsListsSize() {
        HeadlessVulkan.assumeEnabled();
        ByteBuffer code = GlslCompiler.compile("instance counts", InstanceCulling.APPLY,
                Shaderc.shaderc_glsl_compute_shader, GlslCompiler.Settings.OPTIMIZED);
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera instance count test",
                VK_QUEUE_COMPUTE_BIT);
             GpuCompute apply = new GpuCompute(gpu, code, storage(2, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER));
             HostBuffer counts = buffer(gpu, 4 * 4);
             HostBuffer commands = buffer(gpu, 3 * 32);
             HostBuffer values = new HostBuffer(gpu, 16, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT)) {
            MemoryUtil.memFree(code);
            counts.mapped.putInt(0, 5).putInt(4, 3).putInt(8, 7).putInt(12, 9);
            int[] counters = {2, 0, 3};
            for (int command = 0; command < counters.length; command++) {
                commands.mapped.putInt(command * 32 + 4, 99).putInt(command * 32 + 20, counters[command]);
            }
            values.mapped.putInt(0, 2);
            HostBuffer[] bound = {counts, commands, values};
            for (int binding = 0; binding < bound.length; binding++) apply.writeBuffer(binding, bound[binding]);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                apply.dispatch(command, 1, 1);
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
            assertEquals(7, commands.mapped.getInt(4), "the first command counts list 2");
            assertEquals(5, commands.mapped.getInt(32 + 4), "the second list 0");
            assertEquals(99, commands.mapped.getInt(64 + 4), "a command past the frame's is left alone");
        }
    }

    /** Compares one instancer's lists with the tests on the CPU; returns how many the view keeps. */
    private static int check(Scene scene, int instancer, ByteBuffer instances, ByteBuffer counts, int listStart) {
        Set<Integer> view = new TreeSet<>();
        Set<Integer> shadow = new TreeSet<>();
        int list = listStart + instancer * 2 * PER_INSTANCER;
        for (int slot = 0; slot < counts.getInt(instancer * 8); slot++) view.add(instances.getInt((list + slot) * 4));
        for (int slot = 0; slot < counts.getInt(instancer * 8 + 4); slot++) {
            shadow.add(instances.getInt((list + PER_INSTANCER + slot) * 4));
        }
        for (int index = 0; index < PER_INSTANCER; index++) {
            Matrix4f placed = scene.placed(instancer, index);
            Vector3f centre = placed.transformPosition(new Vector3f(SPHERE.x, SPHERE.y, SPHERE.z));
            float radius = SPHERE.w * scale(placed) + InstanceCulling.MARGIN;
            float edge = edge(scene.planes(), centre, radius);
            String name = "instancer " + instancer + " instance " + index;
            if (Math.abs(edge) > EDGE) assertEquals(edge > 0.0F, view.contains(index), name + " in view");
            Vector3f near = new Vector3f(centre).sub(scene.camera());
            assertEquals(scene.volume().visible(near.x - radius, near.y - radius, near.z - radius, near.x + radius,
                    near.y + radius, near.z + radius), shadow.contains(index), name + " casts");
        }
        return view.size();
    }

    private static HostBuffer buffer(HeadlessVulkan.Device gpu, long bytes) {
        return new HostBuffer(gpu, bytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
    }

    private static int[] storage(int count, int last) {
        int[] types = new int[count + 1];
        Arrays.fill(types, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER);
        types[count] = last;
        return types;
    }

    /** Flywheel's transformBoundingSphere: the longest axis scales the radius. */
    private static float scale(Matrix4f matrix) {
        Vector3f axis = new Vector3f();
        float longest = 0.0F;
        for (int column = 0; column < 3; column++) longest = Math.max(longest, matrix.getColumn(column, axis).length());
        return longest;
    }

    /** The least margin by which the sphere clears a plane; negative when it is outside one. */
    private static float edge(Vector4f[] planes, Vector3f centre, float radius) {
        float least = Float.MAX_VALUE;
        for (Vector4f plane : planes) {
            least = Math.min(least, plane.x * centre.x + plane.y * centre.y + plane.z * centre.z + plane.w + radius);
        }
        return least;
    }
}
