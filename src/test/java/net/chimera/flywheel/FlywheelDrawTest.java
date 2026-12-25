// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.lwjgl.vulkan.VK10.*;

import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.instance.Instance;
import dev.engine_room.flywheel.api.instance.InstanceHandle;
import dev.engine_room.flywheel.api.instance.InstanceType;
import dev.engine_room.flywheel.api.instance.InstanceWriter;
import dev.engine_room.flywheel.api.layout.FloatRepr;
import dev.engine_room.flywheel.api.layout.IntegerRepr;
import dev.engine_room.flywheel.api.layout.Layout;
import dev.engine_room.flywheel.api.material.CardinalLightingMode;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.api.model.IndexSequence;
import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.vertex.MutableVertexList;
import dev.engine_room.flywheel.lib.material.SimpleCutoutShader;
import dev.engine_room.flywheel.lib.material.SimpleFogShader;
import dev.engine_room.flywheel.lib.material.SimpleLightShader;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import dev.engine_room.flywheel.lib.material.SimpleMaterial;
import dev.engine_room.flywheel.lib.material.SimpleMaterialShaders;
import dev.engine_room.flywheel.lib.model.QuadIndexSequence;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.chimera.flywheel.ShaderAssembly.Binding;
import net.chimera.render.WrittenMemory;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.shaderpack.InstancedTerrainStageTest;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.GpuImage;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.model.IQuadTransformer;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;

/**
 * Instances drawn through the assembled shaders land where their data says and look as their material says. The
 * view is 16 blocks square, 4 pixels a block, seen along -z with y up. Needs {@code -Pchimera.gpu=true}.
 */
final class FlywheelDrawTest {
    private static final int SIZE = 64;
    private static final int CLEAR = 0x404040;
    private static final int RED = 0xFF0000;
    private static final int GREEN = 0x00FF00;
    private static final int BLUE = 0x0000FF;
    private static final int YELLOW = 0xFFFF00;
    private static final int WHITE = 0xFFFFFF;
    /** The lightmap texel for block light 8 and sky light 4, and the overlay texel that replaces what is under it. */
    private static final int LIT = 0x8040FF;
    private static final int OVERLAID = 0x2060A0;
    private static final ResourceLocation WHITE_TEXTURE = ResourceLocation.parse("test:white");
    /** The breaking overlay's texture: its left texel and its right. */
    private static final int BROKEN = 0x305070;
    private static final int CRACKED = 0x705030;
    private static final ResourceLocation BREAKING_TEXTURE = ResourceLocation.parse("test:breaking");
    /** A program's descriptors in the order of their bindings; a layer's take all of its images. */
    private static final int[] DESCRIPTORS = {VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,
            VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER_DYNAMIC, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
            VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
            VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,
            VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER};
    private static final int LAYER_BOUNDS = Binding.DIFFUSE_TEXTURE.ordinal() + 1;
    /** A mesh's vertex as MeshPool lays it out. */
    private static final int[] FORMATS = {VK_FORMAT_R32G32B32_SFLOAT, VK_FORMAT_R8G8B8A8_UNORM,
            VK_FORMAT_R32G32_SFLOAT, VK_FORMAT_R16G16_SINT, VK_FORMAT_R16G16_SINT, VK_FORMAT_R8G8B8A8_SNORM,
            VK_FORMAT_R32G32_SFLOAT, VK_FORMAT_R32_SINT, VK_FORMAT_R32_SINT, VK_FORMAT_R32_SINT, VK_FORMAT_R32_SINT};
    private static final int[] OFFSETS = {0, 12, 16, 24, 28, 32, 36, 44, 48, 52, 56};
    /** Opaque on its left half and clear on its right. */
    private static final ResourceLocation HALF_TEXTURE = ResourceLocation.parse("test:half");
    private static final Layout LAYOUT = new Layouts().matrix("pose", FloatRepr.FLOAT, 4)
            .vector("color", FloatRepr.NORMALIZED_UNSIGNED_BYTE, 4).vector("light", IntegerRepr.SHORT, 2)
            .vector("overlay", IntegerRepr.SHORT, 2).build();
    private static final PlacedType TYPE = new PlacedType();
    /** A light shader half a texel on, to the middle of the lightmap's texel for a whole light level. */
    private static final String LOOKUP = """
            void flw_shaderLight() {
                FlwLightAo light;
                if (flw_light(flw_vertexPos.xyz, flw_vertexNormal, light)) {
                    flw_fragLight = light.light + 0.5 / 16.0;
                    flw_fragColor.rgb *= light.ao;
                } else {
                    flw_fragColor.rgb = vec3(0.0);
                }
            }
            """;

    /** The same, asked the way Sable's replacements for Flywheel's light shaders ask. */
    private static final String SHIP_LOOKUP = """
            void flw_shaderLight() {
                #ifdef FLW_EMBEDDED
                FlwLightAo light;
                ivec3 origin = flw_vertexLightingSceneId != 0 ? ivec3(0) : flw_renderOrigin;
                if (flw_light(flw_vertexLightingSceneId, flw_vertexLightingPos.xyz, flw_vertexNormal, origin, light)) {
                    flw_fragLight = light.light + 0.5 / 16.0;
                    flw_fragColor.rgb *= light.ao;
                } else {
                    flw_fragColor.rgb = vec3(0.0);
                }
                flw_fragLight.y *= flw_skyLightScale;
                #endif
            }
            """;

    /** One block's light, as Sable's replacement for Flywheel's flat light shader asks for it. */
    private static final String SHIP_FETCH = """
            void flw_shaderLight() {
                #ifdef FLW_EMBEDDED
                vec2 light;
                ivec3 origin = flw_vertexLightingSceneId != 0 ? ivec3(0) : flw_renderOrigin;
                ivec3 block = ivec3(floor(flw_vertexLightingPos.xyz)) + origin;
                if (flw_lightFetch(flw_vertexLightingSceneId, block, light)) flw_fragLight = light + 0.5 / 16.0;
                #endif
            }
            """;

    /** An instance with a pose, a colour, a light and an overlay coordinate, as Flywheel's own have. */
    private static final class Placed implements Instance {
        private final InstanceHandle handle;
        final Matrix4f pose = new Matrix4f();
        int colour = WHITE;
        int alpha = 255;
        int blockLight;
        int skyLight;
        int overlayU;
        int overlayV;

        Placed(InstanceHandle handle) {
            this.handle = handle;
        }

        @Override
        public InstanceType<?> type() {
            return TYPE;
        }

        @Override
        public InstanceHandle handle() {
            return handle;
        }

        Placed at(float x, float y, float z, int colour) {
            pose.translation(x, y, z);
            this.colour = colour;
            setChanged();
            return this;
        }
    }

    private static final class PlacedType implements InstanceType<Placed> {
        @Override
        public Placed create(InstanceHandle handle) {
            return new Placed(handle);
        }

        @Override
        public Layout layout() {
            return LAYOUT;
        }

        @Override
        public InstanceWriter<Placed> writer() {
            return (address, placed) -> {
                placed.pose.getToAddress(address);
                MemoryUtil.memPutByte(address + 64, (byte) (placed.colour >> 16));
                MemoryUtil.memPutByte(address + 65, (byte) (placed.colour >> 8));
                MemoryUtil.memPutByte(address + 66, (byte) placed.colour);
                MemoryUtil.memPutByte(address + 67, (byte) placed.alpha);
                MemoryUtil.memPutShort(address + 68, (short) placed.blockLight);
                MemoryUtil.memPutShort(address + 70, (short) placed.skyLight);
                MemoryUtil.memPutShort(address + 72, (short) placed.overlayU);
                MemoryUtil.memPutShort(address + 74, (short) placed.overlayV);
            };
        }

        @Override
        public ResourceLocation vertexShader() {
            return ResourceLocation.parse("test:instance/placed.vert");
        }

        @Override
        public ResourceLocation cullShader() {
            return vertexShader();
        }
    }

    /** A white quad facing +z from the origin to (width, 1), its texture stretched across it once. */
    private static Mesh quad(float width) {
        return quad(width, false);
    }

    private static Mesh quad(float width, boolean swapUv) {
        return new Mesh() {
            @Override
            public int vertexCount() {
                return 4;
            }

            @Override
            public void write(MutableVertexList list) {
                float[][] corners = {{0, 0}, {1, 0}, {1, 1}, {0, 1}};
                for (int i = 0; i < 4; i++) {
                    list.x(i, corners[i][0] * width);
                    list.y(i, corners[i][1]);
                    list.z(i, 0);
                    list.r(i, 1);
                    list.g(i, 1);
                    list.b(i, 1);
                    list.a(i, 1);
                    list.u(i, corners[i][swapUv ? 1 : 0]);
                    list.v(i, corners[i][swapUv ? 0 : 1]);
                    list.overlay(i, 0);
                    list.light(i, 0);
                    list.normalX(i, 0);
                    list.normalY(i, 0);
                    list.normalZ(i, 1);
                }
            }

            @Override
            public IndexSequence indexSequence() {
                return QuadIndexSequence.INSTANCE;
            }

            @Override
            public int indexCount() {
                return 6;
            }

            @Override
            public Vector4fc boundingSphere() {
                return new Vector4f(0, 0, 0, width);
            }
        };
    }

    /** A material whose shaders do nothing: no fog, no cutout, no shading, the white texture. */
    private static SimpleMaterial.Builder plain() {
        return SimpleMaterial.builder()
                .shaders(new SimpleMaterialShaders(ResourceLocation.parse("test:material/plain.vert"),
                        ResourceLocation.parse("test:material/plain.frag")))
                .fog(new SimpleFogShader(ResourceLocation.parse("test:fog/none.glsl")))
                .cutout(new SimpleCutoutShader(ResourceLocation.parse("flywheel:cutout/off.glsl")))
                .light(new SimpleLightShader(ResourceLocation.parse("test:light/none.glsl")))
                .texture(WHITE_TEXTURE).useLight(false).useOverlay(false)
                .cardinalLightingMode(CardinalLightingMode.OFF);
    }

    /**
     * One device for the class: NVIDIA's driver frees a new device's worker-thread state on vkDestroyDevice even
     * if a worker has not run yet, and on a busy machine that worker later crashes the JVM.
     */
    private static HeadlessVulkan.Device device;

    private static HeadlessVulkan.Device device() {
        if (device == null) device = new HeadlessVulkan.Device("Chimera Flywheel draw test", VK_QUEUE_GRAPHICS_BIT);
        return device;
    }

    @AfterAll
    static void closeDevice() {
        if (device != null) device.close();
    }

    /** One frame slot of an engine's data on the class's device, drawn as VulkanDrawer draws it. */
    private static final class Scene implements AutoCloseable {
        private final HeadlessVulkan.Device gpu = device();
        private final GpuDraw target;
        private final HostBuffer motionView;
        private final List<Runnable> closers = new ArrayList<>();
        private final Map<ResourceLocation, GpuImage> textures = new HashMap<>();
        private final GpuImage lightmap = texture(16, 16, lightmap());
        private final GpuImage overlay;
        private final HostBuffer pixels;
        private final Map<Object, GpuDraw.Pipeline> pipelines = new HashMap<>();
        private final Map<Object, Model> models = new HashMap<>();
        private final ModShaders files = new ModShaders()
                .put("test:instance/placed.vert", """
                        void flw_instanceVertex(in FlwInstance i) {
                            flw_vertexPos = i.pose * flw_vertexPos;
                            flw_vertexNormal = mat3(i.pose) * flw_vertexNormal;
                            flw_vertexColor *= i.color;
                            flw_vertexOverlay = i.overlay;
                            flw_vertexLight = max(vec2(i.light) / 256.0, flw_vertexLight);
                            // every mesh here is one quad; a wrong base vertex shows as magenta
                            if (flw_vertexId > 3u) flw_vertexColor = vec4(1.0, 0.0, 1.0, 1.0);
                        }
                        """)
                .put("test:material/plain.vert", "void flw_materialVertex() {}\n")
                .put("test:material/plain.frag", "void flw_materialFragment() {}\n")
                .put("test:fog/none.glsl", "vec4 flw_fogFilter(vec4 color) { return color; }\n")
                // Flywheel's linear fog
                .put("test:fog/linear.glsl", """
                        vec4 flw_fogFilter(vec4 color) {
                            if (flw_distance <= flw_fogRange.x) return color;
                            float fog = flw_distance < flw_fogRange.y
                                    ? smoothstep(flw_fogRange.x, flw_fogRange.y, flw_distance) : 1.0;
                            return vec4(mix(color.rgb, flw_fogColor.rgb, fog * flw_fogColor.a), color.a);
                        }
                        """)
                .put("flywheel:cutout/off.glsl", "bool flw_discardPredicate(vec4 color) { return false; }\n")
                .put("test:cutout/half.glsl", "bool flw_discardPredicate(vec4 color) { return color.a < 0.5; }\n")
                .put("test:light/none.glsl", "void flw_shaderLight() {}\n")
                .put("test:light/smooth.glsl", """
                        void flw_shaderLight() {
                            FlwLightAo light;
                            if (flw_light(flw_vertexPos.xyz, flw_vertexNormal, light)) {
                                if (flw_material.ambientOcclusion) flw_fragColor.rgb *= light.ao;
                            }
                        }
                        """)
                // what the breaking overlay's material names
                .put("flywheel:fog/none.glsl", "vec4 flw_fogFilter(vec4 color) { return color; }\n")
                .put("flywheel:cutout/one_tenth.glsl",
                        "bool flw_discardPredicate(vec4 color) { return color.a < 0.1; }\n")
                .put("flywheel:light/smooth_when_embedded.glsl", "void flw_shaderLight() {}\n")
                .put("flywheel:light/smooth.glsl", LOOKUP)
                .put("test:light/lookup.glsl", LOOKUP)
                .put("test:light/ship.glsl", SHIP_LOOKUP)
                .put("test:light/fetch.glsl", SHIP_FETCH);
        private final ShaderAssembly assembly = new ShaderAssembly(new ShaderSources(files));
        final Fixtures.Ids ids = new Fixtures.Ids();
        final Instancers instancers = new Instancers(ids, () -> ids.entities);
        private HostBuffer depth;
        String packVertex;
        String packFragment;
        boolean terrain;
        boolean separateAo;
        /** The pack's stages are a Colorwheel program's, with Flywheel's fragment shaders in front of its own. */
        boolean colorwheel;
        /** The pack sets oldLighting, so a Colorwheel program's faces are shaded. */
        boolean oldLighting;
        final Embeddings embeddings = new Embeddings(instancers);
        final UniformBlock block = new UniformBlock();
        /** The depth the picture is cleared to; the far plane unless a test moves it. */
        float backgroundDepth = 1;
        final LightSections light = new LightSections();
        /** The blocks being broken, whose instances take the breaking overlay. */
        List<Engine.CrumblingBlock> breaking = List.of();
        private final SlotData<Grown> slot = new SlotData<>(Grown::new);
        private final MeshBuffers<Grown> meshes = new MeshBuffers<>(Grown::new);

        Scene() {
            this(false);
        }

        Scene(boolean motion) {
            target = new GpuDraw(gpu, SIZE, SIZE, motion ? VK_FORMAT_R32G32_UINT : VK_FORMAT_R8G8B8A8_UNORM);
            pixels = host(SIZE * SIZE * (motion ? 8 : 4), VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            motionView = motion ? host(288, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT) : null;
            if (motion) {
                terrain = true;
                packVertex = InstancedTerrainStageTest.motionVertex();
                // ViewUBO's two matrices and two vec4s, then the current and previous pixel-space clip transforms
                Matrix4f clip = new Matrix4f().scaling(SIZE / 16F, SIZE / 16F, 1);
                clip.get(160, motionView.mapped);
                clip.get(224, motionView.mapped);
            }
            textures.put(WHITE_TEXTURE, texture(1, 1, texels(1, WHITE, 255)));
            ByteBuffer cracks = texels(2, BROKEN, 255);
            cracks.putInt(4, CRACKED << 8 | 255);
            textures.put(BREAKING_TEXTURE, texture(2, 1, cracks));
            ByteBuffer half = texels(2, WHITE, 255);
            half.put(7, (byte) 0);
            textures.put(HALF_TEXTURE, texture(2, 1, half));
            ByteBuffer overlaid = texels(256, WHITE, 255);
            // texel (3, 5), without alpha: the overlay colour shows instead of what is under it
            overlaid.putInt((5 * 16 + 3) * 4, OVERLAID << 8);
            overlay = texture(16, 16, overlaid);
            // depth from 0 to 1, as VulkanMod's Matrix4fM makes the game's projections
            Matrix4f view = new Matrix4f().ortho(-8, 8, -8, 8, -10, 10, true);
            block.set(FlwUniform.VIEW, new Matrix4f());
            block.set(FlwUniform.PROJECTION, view);
            block.set(FlwUniform.VIEW_PROJECTION, view);
            block.set(FlwUniform.FOG_RANGE, 1000, 2000);
        }

        /** A drawing buffer of a frame slot: replaced by a larger one when it is outgrown. */
        private final class Grown implements WrittenMemory {
            HostBuffer buffer;

            @Override
            public boolean ensure(long bytes) {
                if (buffer != null && buffer.mapped.capacity() >= bytes) return false;
                // any of a slot's buffers, as the game's are
                buffer = host(bytes, VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT
                        | VK_BUFFER_USAGE_VERTEX_BUFFER_BIT | VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
                return true;
            }

            @Override
            public long address() {
                return MemoryUtil.memAddress(buffer.mapped);
            }
        }

        private HostBuffer host(long bytes, int usage) {
            HostBuffer buffer = new HostBuffer(gpu, bytes, usage);
            MemoryUtil.memSet(buffer.mapped, 0);
            closers.add(buffer::close);
            return buffer;
        }

        /** Red rises with block light and green with sky light, 16 a level. */
        private static ByteBuffer lightmap() {
            ByteBuffer texels = ByteBuffer.allocate(256 * 4);
            for (int i = 0; i < 256; i++) texels.putInt(i * 4, (i % 16 * 16) << 24 | (i / 16 * 16) << 16 | 0xFFFF);
            return texels;
        }

        /** {@code count} RGBA texels of one colour. */
        private static ByteBuffer texels(int count, int rgb, int alpha) {
            ByteBuffer texels = ByteBuffer.allocate(count * 4);
            for (int i = 0; i < count; i++) texels.putInt(i * 4, rgb << 8 | alpha);
            return texels;
        }

        private GpuImage texture(int width, int height, ByteBuffer texels) {
            GpuImage image = new GpuImage(gpu, VK_FORMAT_R8G8B8A8_UNORM, width, height,
                    VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT, VK_IMAGE_ASPECT_COLOR_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT);
            closers.add(image::close);
            HostBuffer staging = host(texels.capacity(), VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
            staging.mapped.put(0, texels, 0, texels.capacity());
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                image.transition(stack, command, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
                vkCmdCopyBufferToImage(command, staging.buffer, image.image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        image.region(stack));
                image.transition(stack, command, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                gpu.submitAndWait(stack);
            }
            return image;
        }

        /** A new instance of the mesh; instances of one mesh and material in one place share an instancer. */
        Placed place(Mesh mesh, Material material, Embedding embedding) {
            Model model = models.computeIfAbsent(List.of(mesh, material),
                    key -> Fixtures.model(new Model.ConfiguredMesh(material, mesh)));
            return instancers.instancer(new InstancerKey<>(embedding, VisualOwner.NONE, TYPE, model, 0))
                    .createInstance();
        }

        /** The pipeline for a draw, with this frame's buffers and the draw's texture in its descriptor set. */
        private GpuDraw.Pipeline pipeline(DrawCall call) {
            ProgramKey program = call.program();
            // motion goes to integers, which do not blend
            boolean blend = motionView == null && (call.material().transparency() == Transparency.TRANSLUCENT
                    || call.material().transparency() == Transparency.ORDER_INDEPENDENT);
            boolean breaking = call.breaking() != DrawCall.WHOLE;
            var key = List.of(program, blend, call.material().texture(), target.compare());
            GpuDraw.Pipeline pipeline = pipelines.computeIfAbsent(key,
                    ignored -> {
                        int[] descriptors = Arrays.copyOf(DESCRIPTORS, breaking || motionView != null ? 10 : 9);
                        String stage = packVertex == null ? assembly.vertex(program)
                                : terrain ? assembly.packTerrainVertex(program, packVertex, 0)
                                : assembly.packVertex(program, packVertex, 0);
                        if (separateAo) stage = ChimeraTerrainPipelines.withSeparateAo(stage);
                        String colour = packFragment;
                        if (colorwheel) {
                            var stages = assembly.packColorwheel(program, packVertex, packFragment, 0, oldLighting);
                            stage = stages.vertex();
                            colour = stages.fragment();
                        }
                        if (motionView != null) {
                            descriptors[9] = VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
                            var motion = InstancedTerrainStageTest.motion(stage);
                            stage = motion.vertex();
                            colour = motion.fragment();
                        }
                        ByteBuffer vertex = GlslCompiler.compile(program + ".vert", stage,
                                Shaderc.shaderc_glsl_vertex_shader, GlslCompiler.Settings.OPTIMIZED);
                        if (colour == null) colour = assembly.fragment(program);
                        ByteBuffer fragment = GlslCompiler.compile(program + ".frag", colour,
                                Shaderc.shaderc_glsl_fragment_shader, GlslCompiler.Settings.OPTIMIZED);
                        try {
                            return target.pipeline(vertex, fragment, MeshPool.VERTEX_BYTES, FORMATS, OFFSETS,
                                    blend, descriptors);
                        } finally {
                            MemoryUtil.memFree(vertex);
                            MemoryUtil.memFree(fragment);
                        }
                    });
            writeBuffers(pipeline);
            if (motionView != null) pipeline.descriptors.writeBuffer(9, motionView);
            pipeline.descriptors.writeImage(Binding.DIFFUSE_TEXTURE.ordinal(),
                    textures.get(call.material().texture()), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            if (breaking) {
                pipeline.descriptors.writeImage(Binding.CRUMBLING_TEXTURE.ordinal(), textures.get(BREAKING_TEXTURE),
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
            pipeline.descriptors.writeImage(Binding.OVERLAY_TEXTURE.ordinal(), overlay,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            pipeline.descriptors.writeImage(Binding.LIGHT_TEXTURE.ordinal(), lightmap,
                    VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            return pipeline;
        }

        /** This frame's buffers, in the order both a part's program and its depth's bind them. */
        private void writeBuffers(GpuDraw.Pipeline pipeline) {
            pipeline.descriptors.writeBuffer(Binding.UNIFORMS.ordinal(), slot.uniforms.buffer);
            pipeline.descriptors.writeBuffer(Binding.DRAW.ordinal(), slot.draws.buffer, InstancedDraw.UNIFORM_BYTES);
            pipeline.descriptors.writeBuffer(Binding.INSTANCES.ordinal(), slot.instances.buffer);
            pipeline.descriptors.writeBuffer(Binding.EMBEDDINGS.ordinal(), slot.embeddings.buffer);
            pipeline.descriptors.writeBuffer(Binding.LIGHT_LUT.ordinal(), slot.lightTable.buffer);
            pipeline.descriptors.writeBuffer(Binding.LIGHT_SECTIONS.ordinal(), slot.lightData.buffer);
        }

        /** @param bounds as DepthLayers.into takes them */
        private GpuDraw.Pipeline layerPipeline(DrawCall call, GpuDraw.Layer... bounds) {
            var stages = assembly.packLayer(call.program(), packVertex, 0);
            target.depthTest(VK_COMPARE_OP_LESS_OR_EQUAL, false);
            GpuDraw.Pipeline pipeline = compiled(call.program(), stages.vertex(), stages.fragment(), false,
                    DESCRIPTORS.length);
            writeBuffers(pipeline);
            pipeline.descriptors.writeImage(Binding.DIFFUSE_TEXTURE.ordinal(),
                    textures.get(call.material().texture()), VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            for (int i = 0; i < 3; i++) {
                GpuDraw.Layer bound = i < bounds.length ? bounds[i] : null;
                pipeline.descriptors.writeImage(LAYER_BOUNDS + i,
                        bound == null ? textures.get(WHITE_TEXTURE) : bound.depth,
                        VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            }
            return pipeline;
        }

        private GpuDraw.Pipeline compiled(ProgramKey program, String vertexSource, String fragmentSource,
                                          boolean blend, int descriptors) {
            ByteBuffer vertex = GlslCompiler.compile(program + ".vert", vertexSource,
                    Shaderc.shaderc_glsl_vertex_shader, GlslCompiler.Settings.OPTIMIZED);
            ByteBuffer fragment = GlslCompiler.compile(program + ".frag", fragmentSource,
                    Shaderc.shaderc_glsl_fragment_shader, GlslCompiler.Settings.OPTIMIZED);
            try {
                return target.pipeline(vertex, fragment, MeshPool.VERTEX_BYTES, FORMATS, OFFSETS, blend,
                        Arrays.copyOf(DESCRIPTORS, descriptors));
            } finally {
                MemoryUtil.memFree(vertex);
                MemoryUtil.memFree(fragment);
            }
        }

        /** Draws opaque parts as listed, then see-through ones in {@code count} layers, as DepthLayers does. */
        void renderLayers(int count) {
            List<InstancedDraw> draws = prepare(1);
            slot.sync(block, instancers, embeddings, light, 0, draw -> false);
            meshes.sync(instancers.meshes);
            List<DrawCall> opaque = new ArrayList<>();
            List<DrawCall> glass = new ArrayList<>();
            for (int i = 0; i < draws.size(); i++) {
                DrawCall call = DrawCall.of(i, draws.get(i));
                (call.material().transparency() == Transparency.OPAQUE ? opaque : glass).add(call);
            }
            GpuDraw.Layer world = target.layer();
            List<GpuDraw.Layer> layers = new ArrayList<>();
            for (int i = 0; i < count; i++) layers.add(target.layer());
            List<GpuDraw.Pipeline> drawn = opaque.stream().map(this::pipeline).toList();
            target.depthTest(VK_COMPARE_OP_EQUAL, true);
            List<GpuDraw.Pipeline> glassAtDepth = glass.stream().map(this::pipeline).toList();
            depth = host(SIZE * SIZE * 4L, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                target.begin(stack, command, 0, 0, 0, 1);
                target.end(command);
                drawInto(stack, command, world, true, opaque, drawn);
                for (int i = 0; i < count; i++) {
                    GpuDraw.Layer nearer = i == 0 ? null : layers.get(i - 1);
                    drawInto(stack, command, layers.get(i), true, glass,
                            depths(glass, nearer, world, i == count - 1 ? layers.get(0) : null));
                }
                for (int i = count - 1; i >= 0; i--) {
                    drawInto(stack, command, layers.get(i), false, glass, glassAtDepth);
                }
                drawInto(stack, command, world, false, glass, depths(glass, null, null, layers.get(0)));
                vkCmdCopyImageToBuffer(command, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        pixels.buffer, target.colour.region(stack));
                world.depth.transition(stack, command, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                        VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                vkCmdCopyImageToBuffer(command, world.depth.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        depth.buffer, world.depth.region(stack));
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
        }

        private List<GpuDraw.Pipeline> depths(List<DrawCall> calls, GpuDraw.Layer... bounds) {
            return calls.stream().map(call -> layerPipeline(call, bounds)).toList();
        }

        private void drawInto(MemoryStack stack, VkCommandBuffer command, GpuDraw.Layer layer, boolean clear,
                              List<DrawCall> calls, List<GpuDraw.Pipeline> pipelines) {
            target.resume(stack, command, layer, clear);
            draw(stack, command, calls, pipelines);
            target.end(command);
        }

        private void draw(MemoryStack stack, VkCommandBuffer command, List<DrawCall> calls,
                          List<GpuDraw.Pipeline> pipelines) {
            for (int i = 0; i < calls.size(); i++) {
                DrawCall call = calls.get(i);
                MeshPool.Entry mesh = call.draw().mesh;
                pipelines.get(i).draw(stack, command, meshes.vertices.buffer, meshes.indices.buffer,
                        mesh.mesh.indexCount(), call.instances(), mesh.firstIndex(), mesh.baseVertex(),
                        call.firstInstance(), call.index() * SlotData.DRAW_STEP);
            }
        }

        /** The world's depth after {@link #renderLayers}, 0 at z 10 and 1 at z -10. */
        float depthAt(float x, float y) {
            return depth.mapped.getFloat(((int) ((8 - y) * SIZE / 16) * SIZE + (int) ((x + 8) * SIZE / 16)) * 4);
        }

        /** Prepares and draws a frame as the engine and its drawer do, then reads the picture back. */
        void render() {
            render(0);
        }

        void render(float seconds) {
            render(seconds, null);
        }

        private List<InstancedDraw> prepare(float seconds) {
            boolean motion = motionView != null;
            embeddings.flush(motion, light);
            if (motion) {
                block.keepLastClocks(embeddings.previousOffset());
                block.set(FlwUniform.RENDER_SECONDS, seconds);
            }
            return instancers.prepare(motion);
        }

        /** As {@link #render(float)}, but each draw takes only the instances {@code list} names, as culled. */
        void render(float seconds, int[] list) {
            List<InstancedDraw> draws = prepare(seconds);
            boolean listed = list != null;
            // the list where the cull pass would put the first instancer's
            int listStart = instancers.instanceWords();
            slot.sync(block, instancers, embeddings, light, listed ? InstanceCulling.listWords(instancers) : 0,
                    draw -> listed);
            for (int i = 0; listed && i < list.length; i++) {
                MemoryUtil.memPutInt(slot.instances.address() + 4L * (listStart + i), list[i]);
            }
            meshes.sync(instancers.meshes);
            List<DrawCall> calls = new ArrayList<>();
            for (int i = 0; i < draws.size(); i++) {
                InstancedDraw draw = draws.get(i);
                calls.add(listed ? new DrawCall(i, draw, draw.program(), draw.material, listStart, list.length,
                        DrawCall.WHOLE) : DrawCall.of(i, draw));
            }
            calls.addAll(Crumbling.calls(new FlywheelEngine.Frame(null, Vec3i.ZERO, draws, instancers, embeddings,
                    light), breaking, slot));
            List<GpuDraw.Pipeline> used = calls.stream().map(this::pipeline).toList();
            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkCommandBuffer command = gpu.begin();
                target.begin(stack, command, 0x40 / 255F, 0x40 / 255F, 0x40 / 255F, backgroundDepth);
                draw(stack, command, calls, used);
                target.end(command);
                vkCmdCopyImageToBuffer(command, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        pixels.buffer, target.colour.region(stack));
                HostBuffer.hostReads(stack, command);
                gpu.submitAndWait(stack);
            }
        }

        /** The two half-float pixel moves and the raster depth tag CameraMotion reads. */
        void assertMotion(float x, float y, float dx, float dy) {
            int at = ((int) ((8 - y) * SIZE / 16) * SIZE + (int) ((x + 8) * SIZE / 16)) * 8;
            assertEquals(0.5F, pixels.mapped.getFloat(at + 4), 0.0001F, "depth");
            assertEquals(dx, Float.float16ToFloat(pixels.mapped.getShort(at)), 0.01F, "x motion");
            assertEquals(dy, Float.float16ToFloat(pixels.mapped.getShort(at + 2)), 0.01F, "y motion");
        }

        /** The colour drawn at a point of the level, as 0xRRGGBB. */
        int colourAt(float x, float y) {
            int at = ((int) ((8 - y) * SIZE / 16) * SIZE + (int) ((x + 8) * SIZE / 16)) * 4;
            return (pixels.mapped.get(at) & 0xFF) << 16 | (pixels.mapped.get(at + 1) & 0xFF) << 8
                    | pixels.mapped.get(at + 2) & 0xFF;
        }

        @Override
        public void close() {
            // a test that failed mid-recording leaves the shared command buffer recording
            vkResetCommandBuffer(gpu.command(), 0);
            light.delete();
            block.free();
            embeddings.delete();
            instancers.delete();
            target.close();
            closers.forEach(Runnable::run);
        }
    }

    private static void assertColour(int expected, int actual, String what) {
        for (int shift = 0; shift <= 16; shift += 8) {
            int difference = Math.abs((expected >> shift & 0xFF) - (actual >> shift & 0xFF));
            if (difference > 2) assertEquals(Integer.toHexString(expected), Integer.toHexString(actual), what);
        }
    }

    private static final String ID_VERTEX = "#version 460\n" + InstancedStages.ENTITY_INPUTS + """
            layout(location = 0) flat out uvec4 ids;
            void main() {
                ids = EntityIds;
                gl_Position = flw_viewProjection * vec4(Position, 1.0);
            }
            """;
    private static final String ID_FRAGMENT = """
            #version 460
            layout(location = 0) flat in uvec4 ids;
            layout(location = 0) out vec4 colour;
            void main() {
                colour = vec4(ids == uvec4(53000, 0, 0, 0), ids == uvec4(0, 42, 0, 0), ids == uvec4(0), 1.0);
            }
            """;

    @Test
    void aPackColoursTheSameModelByItsVisual(@TempDir Path shaders) throws IOException {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            scene.packVertex = ID_VERTEX;
            scene.packFragment = ID_FRAGMENT;
            scene.ids.readEntities(shaders, "entity.53000=create:package\n");
            var model = Fixtures.model(new Model.ConfiguredMesh(plain().build(), quad(1)));
            var owners = List.of(scene.instancers.owners.entity("create:package"),
                    scene.instancers.owners.blockEntity(7), VisualOwner.NONE);
            for (int i = 0; i < owners.size(); i++) {
                var key = new InstancerKey<>(null, owners.get(i), TYPE, model, 0);
                scene.instancers.instancer(key).createInstance().at(i * 2, 0, 0, WHITE);
            }
            scene.render();
            assertColour(RED, scene.colourAt(0.5F, 0.5F), "entityId");
            assertColour(GREEN, scene.colourAt(2.5F, 0.5F), "blockEntityId");
            assertColour(BLUE, scene.colourAt(4.5F, 0.5F), "an effect has neither id");
        }
    }

    @Test
    void aFixedAxleSpinsByCreatesClockAndAnInstanceMovesWithItsGantry() throws IOException {
        HeadlessVulkan.assumeEnabled();
        String create = System.getProperty("chimera.create.jar", "");
        assumeTrue(!create.isBlank(), "needs Create's rotating shader");
        try (Scene scene = new Scene(true); var jar = Files.newInputStream(Path.of(create))) {
            scene.files.add(jar);
            var rotating = ShaderAssemblyTest.shippedTypes().stream()
                    .filter(type -> type.vertexShader().getPath().equals("instance/rotating.vert"))
                    .findFirst().orElseThrow();
            var cog = new Fixtures.ShapedType(rotating.layout(), rotating.vertexShader(), (at, dot) -> {
                MemoryUtil.memPutInt(at, -1);
                MemoryUtil.memPutFloat(at + 24, 1); // identity quaternion
                MemoryUtil.memPutFloat(at + 40, 90); // degrees a second
                MemoryUtil.memPutByte(at + 50, (byte) 127); // +z axis
            });
            Material material = plain().build();
            Mesh mesh = quad(1);
            Model model = Fixtures.model(new Model.ConfiguredMesh(material, mesh));
            scene.instancers.instancer(new InstancerKey<>(null, VisualOwner.NONE, cog, model, 0)).createInstance();
            Embedding train = scene.embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
            train.transforms(new Matrix4f().translation(1, 0, 0), new Matrix3f());
            Placed part = scene.place(mesh, material, train).at(2, 0, 0, WHITE);
            scene.render(0);
            scene.assertMotion(0.875F, 0.625F, 0, 0);
            train.transforms(new Matrix4f().translation(3, 1, 0), new Matrix3f());
            part.at(3, 0, 0, WHITE);
            scene.render(1);
            // opposite points on the cog move in opposite directions without changing any instance data
            scene.assertMotion(0.875F, 0.625F, -1, -2);
            scene.assertMotion(0.125F, 0.375F, 1, 2);
            scene.assertMotion(6.5F, 1.5F, -12, -4);
            scene.render(1);
            scene.assertMotion(0.875F, 0.625F, 0, 0);
            scene.assertMotion(6.5F, 1.5F, 0, 0);
            // a stopped rotor moves only by the camera step the previous clip holds
            new Matrix4f().scaling(4, 4, 1).translate(0.5F, 0, 0).get(224, scene.motionView.mapped);
            scene.render(1);
            scene.assertMotion(0.875F, 0.625F, 2, 0);
        }
    }

    @Test
    void aListedDrawDrawsOnlyTheInstancesItsListNames() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Mesh mesh = quad(1);
            Material material = plain().build();
            scene.place(mesh, material, null).at(0, 0, 0, RED);
            scene.place(mesh, material, null).at(2, 0, 0, GREEN);
            scene.place(mesh, material, null).at(4, 0, 0, BLUE);
            scene.render(0, new int[] {2, 0});
            assertColour(RED, scene.colourAt(0.5F, 0.5F), "listed second");
            assertColour(0x404040, scene.colourAt(2.5F, 0.5F), "not listed");
            assertColour(BLUE, scene.colourAt(4.5F, 0.5F), "listed first");
        }
    }

    @Test
    void aListedInstanceMovesFromItsOwnLastPose() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene(true)) {
            Mesh mesh = quad(1);
            Material material = plain().build();
            scene.place(mesh, material, null).at(0, 0, 0, WHITE);
            Placed moving = scene.place(mesh, material, null).at(2, 0, 0, WHITE);
            scene.render(0, new int[] {1});
            moving.at(3, 0, 0, WHITE);
            scene.render(1, new int[] {1});
            // the first list slot holds instance 1, whose last pose was a block to the left
            scene.assertMotion(3.5F, 0.5F, -4, 0);
        }
    }

    @Test
    void aPackCanTakeBakedAndMovingShadeInAlphaWhileOtherDrawsKeepTheBakedColour() {
        HeadlessVulkan.assumeEnabled();
        Mesh mesh = quad(1);
        Object buffer = new Object();
        BakedBlocks.wrote(buffer, new int[4 * IQuadTransformer.STRIDE], new float[] {0.5F, 0.5F, 0.5F, 0.5F},
                1, 0.5F, 0.25F, false);
        BakedBlocks.meshed(buffer, mesh);
        for (boolean separate : new boolean[] {false, true}) {
            try (Scene scene = new Scene()) {
                scene.terrain = true;
                scene.separateAo = separate;
                scene.packVertex = InstancedTerrainStageTest.colourVertex();
                scene.packFragment = """
                        #version 460
                        layout(location = 0) in vec4 tint;
                        layout(location = 0) out vec4 colour;
                        void main() {
                            colour = vec4(tint.rga, 1.0);
                        }
                        """;
                // a completely solid neighbourhood gives 0.2 AO, in addition to the baked 0.5
                scene.light.request(new LongOpenHashSet(new long[] {SectionPos.asLong(0, 0, 0)}));
                scene.light.prepare((x, y, z) -> LightSections.SOLID);
                Material material = plain().ambientOcclusion(true)
                        .light(new SimpleLightShader(ResourceLocation.parse("test:light/smooth.glsl"))).build();
                Embedding ship = scene.embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
                scene.place(mesh, material, ship).at(0, 0, 0, 0x80FFFF).alpha = 128;
                scene.render();
                assertColour(separate ? 0x807F19 : 0x1A3380, scene.colourAt(0.5F, 0.5F), "separateAo " + separate);
            }
        }
        try (Scene scene = new Scene()) {
            scene.place(mesh, plain().build(), null).at(0, 0, 0, WHITE);
            scene.render();
            assertColour(WHITE, scene.colourAt(0.5F, 0.5F), "shaders off");
        }
    }

    @Test
    void bothPackLayoutsRotateTheTextureFrameWithThePartAndItsStructure() {
        HeadlessVulkan.assumeEnabled();
        for (boolean terrain : new boolean[] {true, false}) {
            try (Scene scene = new Scene()) {
                scene.terrain = terrain;
                scene.packVertex = InstancedTerrainStageTest.tangentVertex(terrain);
                scene.packFragment = """
                        #version 460
                        layout(location = 0) flat in vec4 frame;
                        layout(location = 0) out vec4 colour;
                        void main() {
                            colour = vec4(frame.xyw * 0.5 + 0.5, 1.0);
                        }
                        """;
                Material material = plain().build();
                float turn = (float) Math.PI / 2;
                Mesh unit = quad(1);
                scene.place(unit, material, null).at(-4, 0, 0, WHITE);
                scene.place(unit, material, null).at(0, 0, 0, WHITE).pose.rotateZ(turn).scale(2, 1, 1);
                Embedding train = scene.embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
                train.transforms(new Matrix4f().translation(4, 0, 0).rotateZ(turn), new Matrix3f().rotateZ(turn));
                scene.place(quad(1, true), material, train);
                scene.render();
                String lane = terrain ? "terrain" : "entity";
                assertColour(0xFF8000, scene.colourAt(-3.5F, 0.5F), lane + " U along +X");
                assertColour(0x80FF00, scene.colourAt(-0.5F, 1.5F), lane + " U turned to +Y");
                assertColour(0x0080FF, scene.colourAt(3.5F, 0.5F), lane + " mirrored U turned to -X");
            }
        }
    }

    /** Iris's vertices are camera-relative, so a pack's shadow stage may keep only the rotation of its view. */
    @Test
    void bothPackLayoutsStandRelativeToTheCamera() {
        HeadlessVulkan.assumeEnabled();
        for (boolean terrain : new boolean[] {true, false}) {
            try (Scene scene = new Scene()) {
                scene.terrain = terrain;
                scene.packVertex = InstancedTerrainStageTest.tangentVertex(terrain);
                scene.packFragment = """
                        #version 460
                        layout(location = 0) out vec4 colour;
                        void main() { colour = vec4(0.0, 1.0, 0.0, 1.0); }
                        """;
                scene.block.set(FlwUniform.CAMERA_POS, 5, 0, 0, 0);
                scene.place(quad(1), plain().build(), null).at(2, 0, 0, WHITE);
                scene.render();
                String lane = terrain ? "terrain" : "entity";
                assertColour(0x00FF00, scene.colourAt(-2.5F, 0.5F), lane + ": 3 left of the camera");
                assertColour(CLEAR, scene.colourAt(2.5F, 0.5F), lane + ": not where the render origin has it");
            }
        }
    }

    @Test
    void instancesLandWhereTheirPosesPutThemFromSharedBuffers() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Material material = plain().build();
            Mesh unit = quad(1);
            Mesh wide = quad(3);
            scene.place(unit, material, null).at(-6, 2, 0, RED);
            scene.place(wide, material, null).at(0, -3, 0, BLUE);
            scene.place(wide, material, null).at(0, 3, 0, YELLOW);
            scene.render();
            assertColour(RED, scene.colourAt(-5.5F, 2.5F), "the first instancer");
            assertColour(CLEAR, scene.colourAt(-3.5F, 2.5F), "its mesh is the narrow one");
            assertColour(CLEAR, scene.colourAt(0.5F, 0.5F), "nothing at the meshes' own place");
            assertColour(BLUE, scene.colourAt(2.5F, -2.5F), "the second instancer draws the wide mesh");
            assertColour(YELLOW, scene.colourAt(2.5F, 3.5F), "and reads its own instances");
        }
    }

    @Test
    void anEmbeddingMovesItsInstances() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Material material = plain().build();
            Mesh unit = quad(1);
            Embedding ship = scene.embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
            // a quarter turn about z, then 4 up: the block at (2..3, 0..1) lands at (-1..0, 6..7)
            ship.transforms(new Matrix4f().translation(0, 4, 0).rotateZ((float) Math.PI / 2),
                    new Matrix3f().rotateZ((float) Math.PI / 2));
            scene.place(unit, material, ship).at(2, 0, 0, GREEN);
            scene.place(unit, material, null).at(2, 0, 0, RED);
            // a normal matrix that sends the quad's +z normal to (0.6, 0.48, 0.64), which chunk shading makes 0.744
            Embedding ramp = scene.embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
            ramp.transforms(new Matrix4f().translation(4, -4, 0), new Matrix3f().setColumn(2, 0.6F, 0.48F, 0.64F));
            Material shaded = plain().cardinalLightingMode(CardinalLightingMode.CHUNK).build();
            scene.place(unit, shaded, ramp).at(0, 0, 0, WHITE);
            scene.render();
            assertColour(GREEN, scene.colourAt(-0.5F, 6.5F), "turned and lifted with its embedding");
            assertColour(RED, scene.colourAt(2.5F, 0.5F), "the same model in the level stays put");
            assertColour(0xBEBEBE, scene.colourAt(4.5F, -3.5F), "shaded by the embedding's normal matrix");
        }
    }

    @Test
    void aCutoutDiscardsAndATranslucentMaterialBlends() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Mesh wide = quad(4);
            Material cutout = plain().texture(HALF_TEXTURE)
                    .cutout(new SimpleCutoutShader(ResourceLocation.parse("test:cutout/half.glsl"))).build();
            Material glass = plain().transparency(Transparency.TRANSLUCENT).build();
            scene.place(wide, cutout, null).at(-6, 2, 0, RED);
            Placed pane = scene.place(wide, glass, null).at(0, -4, 0, WHITE);
            pane.alpha = 128;
            scene.render();
            assertColour(RED, scene.colourAt(-5.5F, 2.5F), "the opaque half of the texture");
            assertColour(CLEAR, scene.colourAt(-2.5F, 2.5F), "the clear half is discarded");
            assertColour(0xA0A0A0, scene.colourAt(1.5F, -3.5F), "half white over the clear colour");
        }
    }

    @Test
    void lightOverlayAndShadingFollowEachDrawsMaterial() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Mesh unit = quad(1);
            Placed lit = scene.place(unit, plain().useLight(true).build(), null).at(-6, 2, 0, WHITE);
            lit.blockLight = 8 * 16 + 8;
            lit.skyLight = 4 * 16 + 8;
            Placed overlaid = scene.place(unit, plain().useOverlay(true).build(), null).at(0, 2, 0, WHITE);
            overlaid.overlayU = 3;
            overlaid.overlayV = 5;
            scene.place(unit, plain().cardinalLightingMode(CardinalLightingMode.CHUNK).build(), null)
                    .at(4, 2, 0, WHITE);
            scene.place(unit, plain().build(), null).at(-6, -2, 0, WHITE);
            scene.render();
            assertColour(LIT, scene.colourAt(-5.5F, 2.5F), "multiplied by the lightmap texel for its light");
            assertColour(OVERLAID, scene.colourAt(0.5F, 2.5F), "replaced by the overlay texel");
            assertColour(0xCCCCCC, scene.colourAt(4.5F, 2.5F), "a face towards +z in chunk shading is 0.8 bright");
            assertColour(WHITE, scene.colourAt(-5.5F, -1.5F), "a material that asks for none of it");
        }
    }

    @Test
    void theNearerInstanceHidesTheFarther() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Mesh unit = quad(1);
            Material material = plain().build();
            scene.place(unit, material, null).at(2, 2, 1, RED);
            scene.place(unit, material, null).at(2, 2, -1, BLUE);
            scene.place(unit, material, null).at(-4, 2, -1, BLUE);
            scene.place(unit, material, null).at(-4, 2, 1, RED);
            scene.render();
            assertColour(RED, scene.colourAt(2.5F, 2.5F), "drawn first and nearer: the later one fails the depth test");
            assertColour(RED, scene.colourAt(-3.5F, 2.5F), "drawn later and nearer");
        }
    }

    @Test
    void lightIsLookedUpInTheSectionAVertexLiesIn() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            // east of x 0 the level is lit 12 by blocks and 3 by the sky, west of it 2 and 9
            scene.light.request(new LongOpenHashSet(new long[] {SectionPos.asLong(0, 0, 0),
                    SectionPos.asLong(-1, 0, 0)}));
            scene.light.prepare((x, y, z) -> x >= 0 ? 12 | 3 << 4 : 2 | 9 << 4);
            Mesh unit = quad(1);
            Material looked = plain().useLight(true)
                    .light(new SimpleLightShader(ResourceLocation.parse("test:light/lookup.glsl"))).build();
            scene.place(unit, looked, null).at(4, 2, 1, WHITE);
            scene.place(unit, looked, null).at(-6, 2, 1, WHITE);
            scene.place(unit, looked, null).at(4, -6, 1, WHITE);
            scene.render();
            assertColour(0xC030FF, scene.colourAt(4.5F, 2.5F), "the eastern section's light");
            assertColour(0x2090FF, scene.colourAt(-5.5F, 2.5F), "the western section's light");
            assertColour(0x000000, scene.colourAt(4.5F, -5.5F), "below both: no section, so the lookup says so");
        }
    }

    /** A Colorwheel program's fragment stage, which takes Flywheel's results from clrwl_computeFragment. */
    private static String colorwheelFragment(String output) {
        return InstancedTerrainStageTest.colorwheelFragment("""
                #version 460
                layout(binding = 6) uniform sampler2D gtexture;
                layout(location = 0) in vec2 uv;
                layout(location = 0) out vec4 colour;
                void main() {
                    vec4 albedo;
                    vec2 light;
                    float ao;
                    vec4 overlay;
                    clrwl_computeFragment(texture(gtexture, uv), albedo, light, ao, overlay);
                """ + output + "}\n", Binding.OVERLAY_TEXTURE.ordinal());
    }

    @Test
    void aColorwheelProgramLightsEachPixelByTheMaterialsLightShader() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            scene.terrain = true;
            scene.colorwheel = true;
            scene.packVertex = InstancedTerrainStageTest.texCoordVertex();
            scene.packFragment = colorwheelFragment("    colour = vec4(light, ao, 1.0);\n");
            // east of x 0 the level is lit 12 by blocks and 3 by the sky, west of it 2 and 9
            scene.light.request(new LongOpenHashSet(new long[] {SectionPos.asLong(0, 0, 0),
                    SectionPos.asLong(-1, 0, 0)}));
            scene.light.prepare((x, y, z) -> x >= 0 ? 12 | 3 << 4 : 2 | 9 << 4);
            Material looked = plain().ambientOcclusion(true)
                    .light(new SimpleLightShader(ResourceLocation.parse("test:light/lookup.glsl"))).build();
            scene.place(quad(4), looked, null).at(-2, 2, 1, WHITE);
            scene.place(quad(1), looked, null).at(4, -6, 1, WHITE);
            scene.render();
            // a level above the lookup's: half from the lookup and half from Colorwheel, the middle of its texel
            assertColour(0x309FFF, scene.colourAt(-1.5F, 2.5F), "the western section's light at this pixel");
            assertColour(0xCF40FF, scene.colourAt(1.5F, 2.5F), "the eastern section's, on the same quad");
            assertColour(0x080800, scene.colourAt(4.5F, -5.5F), "no section: the light shader blacks it out");
        }
    }

    /**
     * A face toward the ship's +x, which the ship's turn points at the camera. It is lit by the blocks past it along
     * the ship's x, where the light rises; the level's own light around it is something else.
     */
    @Test
    void aTurnedShipsPartIsLitByTheShipsOwnBlocks() {
        HeadlessVulkan.assumeEnabled();
        // 12 by blocks, and a third of the sky's 3
        for (String shader : List.of("ship", "lookup")) {
            turnedShip(shader, false, 0xC010FF);
            turnedShip(shader, true, 0xCF20FF);
        }
        // the block the face is in, not the one past it
        turnedShip("fetch", false, 0x2030FF);
    }

    private static void turnedShip(String shader, boolean colorwheel, int expected) {
        int plot = 1_280_000;
        try (Scene scene = new Scene()) {
            if (colorwheel) {
                scene.terrain = true;
                scene.colorwheel = true;
                scene.packVertex = InstancedTerrainStageTest.texCoordVertex();
                scene.packFragment = colorwheelFragment("    colour = vec4(light, ao, 1.0);\n");
            }
            // where the face is, the level has light of its own
            scene.block.setInts(FlwUniform.RENDER_ORIGIN, 32, 16, 48, 0);
            scene.light.request(new LongOpenHashSet(new long[] {SectionPos.asLong(1, 1, 3),
                    SectionPos.asLong(plot, 4, plot)}));
            scene.light.prepare(Fixtures.withShip((x, y, z) -> x < plot ? 6 | 6 << 4
                    : x - plot * 16 >= 5 ? 12 | 3 << 4 : 2 | 9 << 4, 1, plot));
            Embedding ship = scene.embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
            Matrix4f turn = new Matrix4f().rotateY((float) -Math.PI / 2);
            ship.transforms(turn, turn.normal(new Matrix3f()));
            ship.light(new Embedding.Light(1, new Matrix4f().translation(0, 64, 8), 1 / 3F));
            Material looked = plain().useLight(true).ambientOcclusion(true)
                    .light(new SimpleLightShader(ResourceLocation.parse("test:light/" + shader + ".glsl"))).build();
            scene.place(quad(2), looked, ship).at(4.999F, 2, 5, WHITE).pose.rotateY((float) Math.PI / 2);
            scene.render();
            assertColour(expected, scene.colourAt(-4F, 2.5F), shader);
        }
    }

    /** Flywheel's own light shader runs at a narrow face's corners, and at each pixel of a wider one. */
    @Test
    void aNarrowFaceIsLitAtItsCorners() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            scene.terrain = true;
            scene.colorwheel = true;
            scene.packVertex = InstancedTerrainStageTest.texCoordVertex();
            scene.packFragment = colorwheelFragment("    colour = vec4(light, ao, 1.0);\n");
            scene.light.request(new LongOpenHashSet(new long[] {SectionPos.asLong(0, 0, 0),
                    SectionPos.asLong(-1, 0, 0)}));
            scene.light.prepare((x, y, z) -> x == -5 && y == 5 && z == 1 ? LightSections.SOLID
                    : x >= 0 ? 12 | 3 << 4 : 2 | 9 << 4);
            Material smooth = plain().ambientOcclusion(true)
                    .light(new SimpleLightShader(ResourceLocation.parse("flywheel:light/smooth.glsl"))).build();
            scene.place(quad(1), smooth, null).at(0.5F, 2, 1, WHITE);
            scene.place(quad(2), smooth, null).at(0.5F, 4, 1, WHITE);
            scene.place(quad(2), smooth, null).at(-6, 4, 1, WHITE);
            scene.render();
            // block light rises from 7 at x 0 to 12 at x 1 and stays there; sky light falls from 6 to 3
            assertColour(0xC049FF, scene.colourAt(1.1F, 2.5F), "between the corners' 9.5 and 12");
            assertColour(0xCF40FF, scene.colourAt(1.1F, 4.5F), "this pixel's own");
            assertColour(0x309FD2, scene.colourAt(-4.5F, 4.9F), "the solid block above darkens the edge below it");
            assertColour(0x309FD8, scene.colourAt(-5.1F, 4.9F), "and the corner of the block beside");
        }
    }

    @Test
    void aColorwheelProgramRunsTheMaterialsCutoutAndOverlay() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            scene.terrain = true;
            scene.colorwheel = true;
            scene.packVertex = InstancedTerrainStageTest.texCoordVertex();
            // the hurt tint over the colour, as a pack applies entityColor
            scene.packFragment = colorwheelFragment(
                    "    colour = vec4(mix(albedo.rgb, overlay.rgb, overlay.a), 1.0);\n");
            Material cutout = plain().texture(HALF_TEXTURE)
                    .cutout(new SimpleCutoutShader(ResourceLocation.parse("test:cutout/half.glsl"))).build();
            scene.place(quad(4), cutout, null).at(-6, 2, 0, RED);
            Placed hurt = scene.place(quad(1), plain().useOverlay(true).build(), null).at(0, 2, 0, WHITE);
            hurt.overlayU = 3;
            hurt.overlayV = 5;
            scene.place(quad(1), plain().build(), null).at(4, 2, 0, BLUE);
            scene.render();
            assertColour(RED, scene.colourAt(-5.5F, 2.5F), "the opaque half of the texture");
            assertColour(CLEAR, scene.colourAt(-2.5F, 2.5F), "the material's cutout discards the clear half");
            assertColour(OVERLAID, scene.colourAt(0.5F, 2.5F), "the overlay texel, all of it showing");
            assertColour(BLUE, scene.colourAt(4.5F, 2.5F), "a material without the overlay");
        }
    }

    /** A see-through part of {@code colour}, half opaque. */
    private static void glass(Scene scene, Material material, float x, float z, int colour) {
        // each its own mesh, so that the order they are listed in is the order placed
        Placed pane = scene.place(quad(4), material, null).at(x, 2, z, colour);
        pane.alpha = 128;
    }

    @Test
    void seeThroughPartsBlendInDepthOrderHoweverTheyAreListed() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            scene.terrain = true;
            scene.colorwheel = true;
            scene.packVertex = InstancedTerrainStageTest.texCoordVertex();
            scene.packFragment = colorwheelFragment("    colour = albedo;\n");
            Material glass = plain().transparency(Transparency.ORDER_INDEPENDENT).build();
            scene.place(quad(16), plain().build(), null).at(-8, 2, -6, WHITE);
            glass(scene, glass, -7, 4, RED);
            glass(scene, glass, -7, -2, BLUE);
            glass(scene, glass, -7, 1, GREEN);
            glass(scene, glass, -7, -8, 0);
            glass(scene, glass, 1, 3, RED);
            scene.renderLayers(4);
            // white, then blue, green and red over it, each half
            assertColour(0x9F5F3F, scene.colourAt(-5, 2.5F), "nearest last, and none behind the white");
            assertColour(0xFF7F7F, scene.colourAt(3, 2.5F), "one alone");
            assertColour(WHITE, scene.colourAt(-1, 2.5F), "none");
            assertEquals(0.3F, scene.depthAt(-5, 2.5F), 1e-5F, "the depth is the nearest part's");
            assertEquals(0.35F, scene.depthAt(3, 2.5F), 1e-5F);
            assertEquals(0.8F, scene.depthAt(-1, 2.5F), 1e-5F, "and the world's where there is none");
        }
    }

    /** Also when the pack's program works the position out through a varying. */
    @Test
    void partsDrawAtTheirLayersDepth() {
        HeadlessVulkan.assumeEnabled();
        String plain = InstancedTerrainStageTest.texCoordVertex();
        String varying = plain.replace("layout(location = 0) out vec2 uv;",
                "layout(location = 0) out vec2 uv;\nlayout(location = 1) out vec3 world;")
                .replace("flw_viewProjection * chimeraVertexValue()", "flw_viewProjection * vec4(world - 1000.7, 1.0)")
                .replace("uv = chimera", "world = chimeraVertexValue().xyz + 1000.7;\n    uv = chimera");
        for (String vertex : List.of(plain, varying)) partsDrawAtTheirLayersDepth(vertex);
    }

    private static void partsDrawAtTheirLayersDepth(String vertex) {
        try (Scene scene = new Scene()) {
            scene.terrain = true;
            scene.colorwheel = true;
            scene.packVertex = vertex;
            scene.packFragment = colorwheelFragment("    colour = vec4(0.0, 0.0, 1.0, 0.5);\n");
            Material glass = plain().transparency(Transparency.ORDER_INDEPENDENT).build();
            for (int i = 0; i < 3; i++) glass(scene, glass, -7 + i * 0.37F, 1.3F + i * 0.71F, WHITE);
            scene.renderLayers(4);
            // black, then half blue three times
            assertColour(0x0000DF, scene.colourAt(-5, 2.5F), "each part once");
        }
    }

    /** With DLSS a part's program also works out its motion, which the build for its depth leaves out. */
    @Test
    void aMovingPartDrawsItsMotionAtItsLayersDepth() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene(true)) {
            Material glass = plain().transparency(Transparency.ORDER_INDEPENDENT).build();
            Placed pane = scene.place(quad(1), glass, null).at(2.37F, 0.11F, 0, WHITE);
            scene.render(0);
            pane.at(3.37F, 0.11F, 0, WHITE);
            scene.renderLayers(4);
            scene.assertMotion(3.9F, 0.6F, -4, 0);
        }
    }

    /** A window is clear between its frames, where a pack may still draw what it reflects. */
    @Test
    void aClearPixelDrawsWhatThePackAddsToIt() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            scene.terrain = true;
            scene.colorwheel = true;
            scene.packVertex = InstancedTerrainStageTest.texCoordVertex();
            scene.packFragment = colorwheelFragment("    colour = vec4(albedo.rgb, 0.5);\n");
            Material glass = plain().transparency(Transparency.ORDER_INDEPENDENT).build();
            Material window = plain().texture(HALF_TEXTURE).transparency(Transparency.ORDER_INDEPENDENT).build();
            scene.place(quad(16), plain().build(), null).at(-8, 2, -6, WHITE);
            glass(scene, glass, 0, -2, BLUE);
            for (int z = 0; z < 3; z++) scene.place(quad(8), window, null).at(-4, 2, z, RED);
            scene.renderLayers(3);
            // white, then blue and two of the three reds; the last layer is the blue's, not a third clear pixel's
            assertColour(0xDF1F3F, scene.colourAt(2, 2.5F), "clear");
            assertEquals(0.6F, scene.depthAt(2, 2.5F), 1e-5F, "the depth is what shows by itself");
            assertEquals(0.4F, scene.depthAt(-2, 2.5F), 1e-5F, "the window's own where it is not clear");
        }
    }

    @Test
    void theNearestLayersAreTheOnesKept() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            scene.terrain = true;
            scene.colorwheel = true;
            scene.packVertex = InstancedTerrainStageTest.texCoordVertex();
            scene.packFragment = colorwheelFragment("    colour = albedo;\n");
            Material glass = plain().transparency(Transparency.ORDER_INDEPENDENT).build();
            glass(scene, glass, -7, -5, WHITE);
            glass(scene, glass, -7, 1, GREEN);
            glass(scene, glass, -7, 2, RED);
            scene.renderLayers(2);
            assertColour(0x804000, scene.colourAt(-5, 2.5F), "green under red, without the white behind both");
        }
    }

    @Test
    void aColorwheelProgramReadsTheIdsOfAPartsOwner(@TempDir Path shaders) throws IOException {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            scene.terrain = true;
            scene.colorwheel = true;
            scene.packVertex = InstancedTerrainStageTest.texCoordVertex();
            scene.packFragment = colorwheelFragment("""
                        colour = vec4(chimeraVisualIds.x == 53000 ? 1.0 : 0.0, chimeraVisualIds.y == 42 ? 1.0 : 0.0,
                                chimeraVisualIds == ivec2(-1) ? 1.0 : 0.0, 1.0);
                    """);
            scene.ids.readEntities(shaders, "entity.53000=create:package\n");
            Model model = Fixtures.model(new Model.ConfiguredMesh(plain().build(), quad(1)));
            var owners = List.of(scene.instancers.owners.entity("create:package"),
                    scene.instancers.owners.blockEntity(7), VisualOwner.NONE);
            for (int i = 0; i < owners.size(); i++) {
                scene.instancers.instancer(new InstancerKey<>(null, owners.get(i), TYPE, model, 0)).createInstance()
                        .at(4 * i - 4, 2, 0, WHITE);
            }
            scene.render();
            assertColour(0xFF0000, scene.colourAt(-3.5F, 2.5F), "an entity's part");
            assertColour(0x00FF00, scene.colourAt(0.5F, 2.5F), "a block entity's");
            assertColour(0x0000FF, scene.colourAt(4.5F, 2.5F), "neither's");
        }
    }

    @Test
    void aPackWithOldLightingHasAColorwheelProgramShadeEachFace() {
        HeadlessVulkan.assumeEnabled();
        for (boolean oldLighting : new boolean[] {false, true}) {
            try (Scene scene = new Scene()) {
                scene.terrain = true;
                scene.colorwheel = true;
                scene.oldLighting = oldLighting;
                scene.packVertex = InstancedTerrainStageTest.texCoordVertex();
                scene.packFragment = colorwheelFragment("    colour = vec4(albedo.rgb, 1.0);\n");
                scene.place(quad(1), plain().cardinalLightingMode(CardinalLightingMode.CHUNK).build(), null)
                        .at(0, 2, 0, WHITE);
                scene.render();
                // a face towards +z is 0.8 bright in chunk shading
                assertColour(oldLighting ? 0xCCCCCC : WHITE, scene.colourAt(0.5F, 2.5F), "oldLighting " + oldLighting);
            }
        }
    }

    @Test
    void theBreakingOverlayCoversOnlyTheInstanceBeingBroken() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Mesh unit = quad(1);
            // overlaid, as the overlay's own draw must not be
            Material material = plain().useOverlay(true).build();
            Placed before = scene.place(unit, material, null).at(-4, 2, 0, RED);
            Placed broken = scene.place(unit, material, null).at(0, 2, 0, RED);
            Placed after = scene.place(unit, material, null).at(0, -4, 0, RED);
            for (Placed each : List.of(before, broken, after)) {
                each.overlayU = 3;
                each.overlayV = 5;
            }
            scene.breaking = breaking(broken);
            scene.render();
            assertColour(BROKEN, scene.colourAt(0.25F, 2.5F), "the overlay over the instance being broken");
            assertColour(CRACKED, scene.colourAt(0.75F, 2.5F), "laid across it by where each vertex stands");
            assertColour(OVERLAID, scene.colourAt(-3.5F, 2.5F), "the instance before it is left as it was");
            assertColour(OVERLAID, scene.colourAt(0.5F, -3.5F), "and the one after it");
        }
    }

    @Test
    void theBreakingOverlayTurnsWithItsShip() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Embedding ship = scene.embeddings.create(Vec3i.ZERO, null, VisualOwner.NONE);
            // the block at (0..1, 0..1) lands at (-1..0, 4..5), its left side down
            ship.transforms(new Matrix4f().translation(0, 4, 0).rotateZ((float) Math.PI / 2),
                    new Matrix3f().rotateZ((float) Math.PI / 2));
            scene.breaking = breaking(scene.place(quad(1), plain().build(), ship).at(0, 0, 0, RED));
            scene.render();
            assertColour(BROKEN, scene.colourAt(-0.5F, 4.25F), "the left half of the cracks");
            assertColour(CRACKED, scene.colourAt(-0.5F, 4.75F), "the right half");
        }
    }

    private static List<Engine.CrumblingBlock> breaking(Instance broken) {
        return List.of(new Engine.CrumblingBlock() {
            @Override
            public BlockPos pos() {
                return BlockPos.ZERO;
            }

            @Override
            public int progress() {
                return 7;
            }

            @Override
            public List<Instance> instances() {
                return List.of(broken);
            }
        });
    }

    @Test
    void instancesMeetTerrainAtTheDepthVulkanModGivesIt() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Mesh unit = quad(1);
            Material material = plain().build();
            // terrain all over at z 8, its depth as VulkanMod's own draws write it
            scene.backgroundDepth = vulkanModDepth(8);
            scene.place(unit, material, null).at(2, 2, 9, RED);
            scene.place(unit, material, null).at(-4, 2, 5, RED);
            scene.render();
            assertColour(RED, scene.colourAt(2.5F, 2.5F), "in front of the terrain");
            assertColour(CLEAR, scene.colourAt(-3.5F, 2.5F), "behind it, however near the camera");
        }
    }

    /**
     * The depth VulkanMod's terrain has at {@code z} in the scene's projection: VRenderSystem.applyProjectionMatrix
     * moves the game's clip depth z to (z + w) / 2.
     */
    private static float vulkanModDepth(float z) {
        float game = (10 - z) / 20;
        return (game + 1) / 2;
    }

    @Test
    void fogReadsTheUniformBlock() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Mesh unit = quad(1);
            Material foggy = plain().fog(new SimpleFogShader(ResourceLocation.parse("test:fog/linear.glsl"))).build();
            scene.block.set(FlwUniform.FOG_RANGE, 2, 4);
            scene.block.set(FlwUniform.FOG_COLOR, 0, 0, 1, 1);
            scene.place(unit, foggy, null).at(0, 0, 0, RED);
            scene.place(unit, foggy, null).at(-6, 2, 0, RED);
            scene.render();
            assertColour(RED, scene.colourAt(0.5F, 0.5F), "inside the fog's start");
            assertColour(BLUE, scene.colourAt(-5.5F, 2.5F), "past the fog's end");
        }
    }

    @Test
    void aLaterFrameDrawsWhatChanged() {
        HeadlessVulkan.assumeEnabled();
        try (Scene scene = new Scene()) {
            Mesh unit = quad(1);
            Material material = plain().build();
            Placed first = scene.place(unit, material, null).at(-6, 2, 0, RED);
            Placed second = scene.place(unit, material, null).at(3, -5, 0, GREEN);
            scene.render();
            first.delete();
            second.at(5, 5, 0, GREEN);
            for (int i = 0; i < 40; i++) scene.place(unit, material, null).at(-7 + i % 8, -7, 0, YELLOW);
            scene.instancers.drawn().forEach(PackedInstancer::compact);
            scene.render();
            assertColour(CLEAR, scene.colourAt(-5.5F, 2.5F), "the deleted instance");
            assertColour(CLEAR, scene.colourAt(3.5F, -4.5F), "where the moved one was");
            assertColour(GREEN, scene.colourAt(5.5F, 5.5F), "where it is now");
            assertColour(YELLOW, scene.colourAt(0.5F, -6.5F), "an instance added after the buffer was full");
        }
    }
}
