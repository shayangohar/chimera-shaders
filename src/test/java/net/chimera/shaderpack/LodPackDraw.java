// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import net.chimera.dh.LodFacesTest;
import net.chimera.dh.Quads;
import net.chimera.render.PackLodInputs;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.render.shader.HostPipelineLayout;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import net.vulkanmod.vulkan.util.MappedBuffer;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Draws the ground as Distant Horizons' own builder writes it with a pack's dh_terrain and dh_water, on the GPU, and
 * compares the depth each leaves with where the ground is. Then hills, whole and without the sides that are left out,
 * which have to look the same. The vertex stage is the one the game draws with; no colours are drawn, as those would
 * need every image a pack reads.
 */
final class LodPackDraw implements AutoCloseable {
    private static final int SIZE = 128;
    private static final float NEAR = 20;
    private static final int DISTANCE = 512;
    private static final float FAR = PackLodInputs.farPlane(DISTANCE);
    /** Where the ground lies and how far it goes each way, from the camera. */
    private static final float GROUND = -60;
    private static final int REACH = 256;
    /** Records before the ground's, so that a draw has to find its own; the origins have as many. */
    private static final int SKIPPED = 7;
    private static final int MOST_QUADS = 1 << 14;
    /** How high over hills and under a roof the camera is: over both, between them, and in a valley. */
    private static final float[] HEIGHTS = {300, 150, 60};
    /** Places its LODs by a matrix that one of its computes writes, and none run here. */
    private static final Set<String> UNPLACED = Set.of("Alpha Piscium v1.10.0.zip");
    private static final String NO_COLOURS = "#version 460\nvoid main() {}\n";

    private final HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("chimera-pack-lods", VK_QUEUE_GRAPHICS_BIT);
    private final GpuDraw target = new GpuDraw(gpu, SIZE, SIZE);
    private final GpuDraw.Layer depth = target.layer();
    private final List<AutoCloseable> held = new ArrayList<>();
    private final HostBuffer indices = host(MOST_QUADS * 6 * 4, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
    private final HostBuffer nothing = host(16, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
    private final HostBuffer read = host(SIZE * SIZE * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
    private final Matrix4f projection = new Matrix4f().setPerspective((float) Math.toRadians(70), 1, NEAR, FAR);
    /** Looking down a little and to the side, mid-step. */
    private final Matrix4f view = new Matrix4f().translate(0.05F, -0.1F, 0).rotateZ(0.02F).rotateX(0.5F).rotateY(0.6F);

    private HostBuffer host(int bytes, int usage) {
        HostBuffer buffer = new HostBuffer(gpu, bytes, usage);
        held.add(buffer);
        return buffer;
    }

    /** Checks a pack's programs in the dimension {@code analysis} is of; one that draws no LODs passes. */
    static void check(String pack, PackProbe.Analysis analysis, List<String> failures) {
        if (!Boolean.getBoolean("chimera.gpu") || !analysis.plan().lods().drawn() || UNPLACED.contains(pack)) return;
        try (LodPackDraw draw = new LodPackDraw()) {
            for (LodProgram program : List.of(LodProgram.TERRAIN, LodProgram.WATER)) {
                for (String failure : draw.check(analysis.plan(), program)) {
                    failures.add(pack + " " + program.programName() + " on the GPU: " + failure);
                }
            }
        }
    }

    private static byte[] ground(LodProgram program) {
        boolean water = program == LodProgram.WATER;
        byte material = (water ? EDhApiBlockMaterial.WATER : EDhApiBlockMaterial.STONE).index;
        return Quads.compact(3, builder -> {
            for (short x = 0; x < REACH / 4; x++) {
                for (short z = 0; z < REACH / 4; z++) {
                    // every other column is a shade off, so none are merged
                    builder.addQuadUp(x, (short) 10, z, (short) 1, (water ? 0x80000000 : 0xFF000000) | (x + z) % 2,
                            (short) 0, material, 0, (byte) 15, (byte) 0, (short) 0);
                }
            }
        });
    }

    private List<String> check(PackPlan plan, LodProgram lod) {
        PackProgramPlan program = plan.program(lod.programName());
        PackPipelines.PreparedPipeline prepared = PackPipelines.prepare(program, plan.advancedResources(),
                FamilyAdapterRegistry.stageFor(program.name()), PackPipelines.familyVertex(program));
        // a stage between them would need what only the game's pipelines have
        if (!prepared.between().present().isEmpty()) return List.of();
        PackDescriptorLayout own = PackPipelines.prepareLayout(prepared, program.name(), plan.advancedResources());
        int records = own.descriptorBindings().size();
        String vertex = LodPipelines.records(program).stages(PackPipelines.variantInput(prepared.vertex()),
                prepared.fragment(), records).vertex();
        PackDescriptorLayout layout = LodPipelines.descriptors(own, records);
        String wrong = compare(draw(vertex, layout, records, ground(lod), GROUND - 10, null));
        List<String> failures = new ArrayList<>();
        if (wrong != null) failures.add(wrong);
        boolean water = lod == LodProgram.WATER;
        byte[] hills = Quads.compact(3, Quads.hills(10, 80, 200, water ? 0x80 : 0xFF,
                (water ? EDhApiBlockMaterial.WATER : EDhApiBlockMaterial.STONE).index));
        for (float height : HEIGHTS) {
            float[] whole = draw(vertex, layout, records, hills, -height, null);
            float[] facing = draw(vertex, layout, records, hills, -height, LodFacesTest.facing(hills, REACH, REACH));
            int differing = 0;
            for (int i = 0; i < whole.length; i++) if (whole[i] != facing[i]) differing++;
            if (differing > 0) failures.add("sides left out show in " + differing + " pixels from " + height + " up");
        }
        return failures;
    }

    /** Draws {@code quads} of a section whose corner is {@code low} blocks up, or only the {@code runs} of them. */
    private float[] draw(String vertex, PackDescriptorLayout layout, int records, byte[] quads, float low,
                         List<int[]> runs) {
        target.depthTest(VK_COMPARE_OP_LESS, false);
        int[] types = layout.descriptorBindings().stream().sorted(Comparator.comparingInt(
                PackAdvancedResourcePlan.DescriptorBinding::binding)).mapToInt(binding -> switch (binding.type()) {
            case VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC -> VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            case VK_DESCRIPTOR_TYPE_STORAGE_BUFFER_DYNAMIC -> VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
            default -> binding.type();
        }).toArray();
        ByteBuffer drawn = compile(vertex, Shaderc.shaderc_glsl_vertex_shader);
        ByteBuffer empty = compile(NO_COLOURS, Shaderc.shaderc_glsl_fragment_shader);
        GpuDraw.Pipeline pipeline = target.pipeline(drawn, empty, 0, new int[0], new int[0], false, types);
        MemoryUtil.memFree(drawn);
        MemoryUtil.memFree(empty);
        for (UBO block : HostPipelineLayout.uniformBuffers(new PackDescriptorLayout(layout.uniformBlocks(),
                layout.storageBuffers(), layout.images(), null), this::uniform)) {
            HostBuffer buffer = host(1 << 16, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
            if (types[block.getBinding()] == VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER) {
                block.update(MemoryUtil.memAddress(buffer.mapped));
            }
            pipeline.descriptors.writeBuffer(block.getBinding(), buffer);
        }
        writeRecords(pipeline, records, quads, low);
        GpuImage white = image();
        for (PackDescriptorLayout.ImageSlot image : layout.images()) {
            if (!read(vertex, image)) continue;
            if (!image.type().equals("sampler2D")) throw new IllegalStateException(image + " in a vertex stage");
            pipeline.descriptors.writeImage(image.binding(), white, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        }
        return depths(pipeline, runs == null ? List.of(new int[]{0, quads.length / 32}) : runs);
    }

    /** Whether more of {@code vertex} than its declaration names the image. */
    private static boolean read(String vertex, PackDescriptorLayout.ImageSlot image) {
        Matcher names = Pattern.compile("\\b" + Pattern.quote(image.name()) + "\\b").matcher(vertex);
        return names.find() && names.find();
    }

    private void writeRecords(GpuDraw.Pipeline pipeline, int first, byte[] quads, float low) {
        HostBuffer records = host(SKIPPED * 32 + quads.length, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        records.mapped.put(SKIPPED * 32, quads);
        int[] table = Quads.models();
        HostBuffer models = host(table.length * 4, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        models.mapped.asIntBuffer().put(table);
        HostBuffer origins = host((SKIPPED + 1) * 16, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        origins.mapped.asFloatBuffer().put(SKIPPED * 4, new float[]{-REACH, low, -REACH, 0});
        pipeline.descriptors.writeBuffer(first, records);
        pipeline.descriptors.writeBuffer(first + 1, models);
        pipeline.descriptors.writeBuffer(first + 2, origins);
        int[] corners = {0, 1, 2, 2, 3, 0};
        for (int i = 0; i < quads.length / 32 * 6; i++) indices.mapped.putInt(i * 4, i / 6 * 4 + corners[i % 6]);
    }

    private static ByteBuffer compile(String source, int kind) {
        return GlslCompiler.compile("pack lods", source, kind, GlslCompiler.Settings.OPTIMIZED);
    }

    /** White, as the images a LOD has no counterpart of are. */
    private GpuImage image() {
        GpuImage image = new GpuImage(gpu, VK_FORMAT_R8G8B8A8_UNORM, 16, 16,
                VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
                VK_IMAGE_ASPECT_COLOR_BIT);
        held.add(image);
        HostBuffer texels = host(16 * 16 * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        for (int i = 0; i < 16 * 16; i++) texels.mapped.putInt(i * 4, -1);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBuffer command = gpu.begin();
            image.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(command, texels.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    image.region(stack));
            image.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            gpu.submitAndWait(stack);
        }
        return image;
    }

    /** A quiet frame's value of a uniform: what places the LODs, the screen, and otherwise nothing at all. */
    private Supplier<MappedBuffer> uniform(String name, String type) {
        Map<String, Matrix4f> matrices = new HashMap<>(Map.of("dhProjection", projection, "dhPreviousProjection",
                projection, "gbufferModelView", view, "gbufferPreviousModelView", view, "gbufferProjection",
                new Matrix4f(projection).setPerspective((float) Math.toRadians(70), 1, 0.05F, DISTANCE)));
        matrices.put("dhProjectionInverse", projection.invert(new Matrix4f()));
        matrices.put("gbufferModelViewInverse", view.invert(new Matrix4f()));
        matrices.put("gbufferProjectionInverse", matrices.get("gbufferProjection").invert(new Matrix4f()));
        matrices.put("gbufferPreviousProjection", matrices.get("gbufferProjection"));
        matrices.put(UniformRegistry.NORMAL_MATRIX, view.invert(new Matrix4f()).transpose());
        Map<String, Float> numbers = Map.of("dhNearPlane", NEAR, "dhFarPlane", FAR, "near", 0.05F, "far", 32F,
                "viewWidth", (float) SIZE, "viewHeight", (float) SIZE, "aspectRatio", 1F, "alphaTestRef", 0F);
        MappedBuffer value = new MappedBuffer(64);
        MemoryUtil.memSet(value.ptr, 0, 64);
        if (type.equals("mat4")) {
            matrices.getOrDefault(name, new Matrix4f()).getToAddress(value.ptr);
        } else if (type.equals("int")) {
            value.putInt(0, name.equals("dhRenderDistance") ? DISTANCE : 0);
        } else if (type.equals("float")) {
            value.putFloat(0, numbers.getOrDefault(name, 0F));
        } else if (name.equals("sunPosition") || name.equals("shadowLightPosition") || name.equals("upPosition")) {
            // directions packs normalise
            value.putFloat(4, 100);
        }
        return () -> value;
    }

    private float[] depths(GpuDraw.Pipeline pipeline, List<int[]> runs) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBuffer command = gpu.begin();
            target.begin(stack, command, 0, 0, 0, 1);
            target.end(command);
            target.resume(stack, command, depth, true);
            for (int[] run : runs) {
                pipeline.draw(stack, command, nothing, indices, run[1] * 6, 1, 0, (SKIPPED + run[0]) * 4, SKIPPED);
            }
            target.end(command);
            depth.depth.transition(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                    VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            vkCmdCopyImageToBuffer(command, depth.depth.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, read.buffer,
                    depth.depth.region(stack));
            HostBuffer.hostReads(stack, command);
            gpu.submitAndWait(stack);
        }
        float[] depths = new float[SIZE * SIZE];
        read.mapped.asFloatBuffer().get(depths);
        return depths;
    }

    /** How far ahead the ground is at a point of the picture, in pixels; infinite where the view misses it. */
    private float ahead(float column, float row) {
        float slope = (float) Math.tan(Math.toRadians(35));
        Matrix4f back = view.invert(new Matrix4f());
        Vector3f eye = back.transformPosition(new Vector3f());
        Vector3f ray = back.transformDirection(new Vector3f((column / SIZE * 2 - 1) * slope,
                (1 - row / SIZE * 2) * slope, -1));
        float along = ray.y < 0 ? (GROUND - eye.y) / ray.y : Float.POSITIVE_INFINITY;
        return Math.max(Math.abs(eye.x + ray.x * along), Math.abs(eye.z + ray.z * along)) < REACH ? along
                : Float.POSITIVE_INFINITY;
    }

    /**
     * Null when the ground is where it should be: at each pixel as far away as within a pixel of it, as packs jitter,
     * and up to a hundredth besides, as some lower water. Pixels at its edge are left out.
     */
    private String compare(float[] depths) {
        int ground = 0;
        int right = 0;
        int sky = 0;
        int clear = 0;
        String wrong = "";
        for (int i = 0; i < depths.length; i++) {
            float nearest = Float.POSITIVE_INFINITY;
            float farthest = 0;
            for (int corner = 0; corner < 4; corner++) {
                float along = ahead(i % SIZE + 0.5F + corner % 2 * 2 - 1, i / SIZE + 0.5F + corner / 2 * 2 - 1);
                nearest = Math.min(nearest, along);
                farthest = Math.max(farthest, along);
            }
            if (nearest == Float.POSITIVE_INFINITY) {
                sky++;
                if (depths[i] == 1) clear++;
            } else if (farthest < Float.POSITIVE_INFINITY) {
                ground++;
                float shown = 2 * NEAR * FAR / (FAR + NEAR - (depths[i] * 2 - 1) * (FAR - NEAR));
                boolean there = shown > nearest * 0.99F && shown < farthest * 1.01F;
                if (there) right++;
                else if (wrong.isEmpty()) wrong = "; first " + shown + " blocks ahead, not " + nearest;
            }
        }
        if (ground < 2000 || sky < 500) return "the view shows too little: " + ground + " and " + sky + " pixels";
        if (right >= 0.98F * ground && clear >= 0.98F * sky) return null;
        return right + " of " + ground + " ground pixels right, " + clear + " of " + sky + " others clear" + wrong;
    }

    @Override
    public void close() {
        target.close();
        for (AutoCloseable each : held) {
            try {
                each.close();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }
        gpu.close();
    }
}
