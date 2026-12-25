// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.render.vertex.TerrainFaces;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.vulkanmod.render.PipelineManager;
import net.vulkanmod.render.chunk.ChunkArea;
import net.vulkanmod.render.chunk.RenderSection;
import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.render.chunk.util.StaticQueue;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.device.DeviceManager;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.pass.MainPass;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.PipelineState;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.lwjgl.opengl.GL11.GL_LEQUAL;
import static org.lwjgl.vulkan.VK10.VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;

/**
 * Leaves the main view's opaque terrain undrawn where other terrain hides it. The first layer draws what was seen
 * lately, tests every section against the depth that leaves ({@link HiddenTest}), and draws the rest the test finds;
 * the cutout layer follows the same test. What is known from earlier frames only orders the work: a section is left
 * out for this frame's depth alone, and only where {@link HiddenWorth} finds that it pays. Render thread only.
 */
public final class HiddenTerrain {
    private static final HiddenLists LISTS = new HiddenLists();
    private static final List<ChunkArea> AREAS = new ArrayList<>();
    private static final HiddenHistory HISTORY = new HiddenHistory();
    private static final HiddenWorth WORTH = new HiddenWorth();
    private static HiddenTest test;
    private static boolean failed;
    /** Whether the opaque layers being drawn are in {@link #LISTS}. */
    private static boolean listed;
    /** Whether the frame has drawn a view; another in the same frame, such as a mirror's, draws as ever. */
    private static boolean viewed;
    // the layer drawing from them; null for none
    private static TerrainRenderType layer;
    private static GraphicsPipeline pipeline;
    private static int nextArea;
    // the last frame's camera
    private static double lastX;
    private static double lastY;
    private static double lastZ;
    private static int lastEntity;
    private static CameraType lastType;
    // for the GPU timer: the render thread's time in both layers, tested or not
    private static long layerSince;
    private static long cpuNanos;
    private static int cpuFrames;

    private HiddenTerrain() {}

    /** Reads what the frame slot's last tests found, whose fence has passed. */
    static void beginFrame() {
        viewed = false;
        if (test == null) return;
        // what was seen before a rest says nothing of now
        if (!WORTH.worth()) HISTORY.forget();
        int hidden = test.collect(HISTORY);
        if (hidden < 0) return;
        WORTH.found(hidden, DeviceManager.deviceProperties.deviceType() == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU
                ? HiddenWorth.INTEGRATED : HiddenWorth.DISCRETE);
    }

    /** Opens a layer of the main view or of a shadow, its state set and {@code program} about to be bound. */
    public static void open(GraphicsPipeline program, TerrainRenderType type, StaticQueue<ChunkArea> areas,
                            double x, double y, double z) {
        layer = null;
        layerSince = 0;
        if (ChimeraRenderer.shadowPassActive() || ShadowSectionQueue.active()
                || type != TerrainLayers.OPAQUE && type != TerrainRenderType.CUTOUT || !TerrainLayers.drawn(type)) {
            return;
        }
        if (GpuTimer.ENABLED) {
            layerSince = System.nanoTime();
            if (type == TerrainLayers.OPAQUE) cpuFrames++;
        }
        if (type == TerrainLayers.OPAQUE) {
            listed = !viewed && serves(program) && ready() && tests(x, y, z);
            viewed = true;
            if (listed) list(areas, x, y, z);
        } else if (!serves(program)) {
            return;
        }
        if (listed) {
            layer = type;
            pipeline = program;
            nextArea = 0;
        }
    }

    private static boolean tests(double x, double y, double z) {
        if (cut(x, y, z)) forget();
        return WORTH.tests();
    }

    /** Whether the view is another than the last frame's: a teleport, a respawn, another entity or perspective. */
    private static boolean cut(double x, double y, double z) {
        Minecraft minecraft = Minecraft.getInstance();
        Entity entity = minecraft.getCameraEntity();
        int id = entity == null ? 0 : entity.getId();
        CameraType type = minecraft.options.getCameraType();
        boolean cut = id != lastEntity || type != lastType
                || Vector3d.distance(x, y, z, lastX, lastY, lastZ) > DlssHistory.CUT_DISTANCE;
        lastX = x;
        lastY = y;
        lastZ = z;
        lastEntity = id;
        lastType = type;
        return cut;
    }

    /** Starts over in today's order, as what earlier frames saw may be all hidden now. */
    private static void forget() {
        WORTH.restart();
        HISTORY.forget();
        if (test != null) test.release();
    }

    /** Whether the layer's draws with {@code program}, as things are set up, may be split round a test. */
    private static boolean serves(GraphicsPipeline program) {
        return ChimeraConfig.get().hiddenTerrainCulling() && !failed
                && program == PipelineManager.getTerrainDirectShader(null)
                && DeviceManager.device.isDrawIndirectSupported()
                && VRenderSystem.depthTest && VRenderSystem.depthMask && VRenderSystem.depthFun == GL_LEQUAL
                && !PipelineState.blendInfo.enabled && !ChimeraRenderer.packDisablesFrustumCulling()
                && drawsToMainDepth() && fillsTarget();
    }

    /** The viewport VulkanMod sets on entering the main pass again, which the test takes boxes to pixels by. */
    private static boolean fillsTarget() {
        return Renderer.getViewportBox(0) == 0 && Renderer.getViewportBox(1) == 0
                && Renderer.getViewportBox(2) == Vulkan.getSwapChain().getWidth()
                && Renderer.getViewportBox(3) == Vulkan.getSwapChain().getHeight();
    }

    /** Whether the render pass open now can be left and entered again through the main pass. */
    private static boolean drawsToMainDepth() {
        Framebuffer bound = ChimeraMainPass.boundFramebuffer();
        return bound != null && bound.getDepthAttachment() != null
                && bound.getDepthAttachment() == Renderer.getInstance().getMainPass().getDepthAttachment();
    }

    private static boolean ready() {
        if (test != null) return true;
        try {
            test = new HiddenTest();
        } catch (RuntimeException failure) {
            failed = true;
            ChimeraMod.LOGGER.warn("[chimera] hidden terrain culling off", failure);
        }
        return test != null;
    }

    private static void list(StaticQueue<ChunkArea> areas, double x, double y, double z) {
        LISTS.clear();
        AREAS.clear();
        boolean cutout = TerrainLayers.drawn(TerrainRenderType.CUTOUT);
        boolean faces = TerrainBatches.cullsFaces(TerrainLayers.OPAQUE);
        int radius = WorldRenderer.getInstance().getRenderDistance() * 16;
        int cameraX = (int) Math.floor(x);
        int cameraY = (int) Math.floor(y);
        int cameraZ = (int) Math.floor(z);
        for (int i = 0; i < areas.size(); i++) {
            ChunkArea area = areas.get(i);
            StaticQueue<RenderSection> sections = area.sectionQueue;
            LISTS.area();
            AREAS.add(area);
            for (int j = 0; j < sections.size(); j++) {
                RenderSection section = sections.get(j);
                if (!TerrainBatches.withinDistance(x - section.xOffset, y - section.yOffset, z - section.zOffset,
                        radius)) continue;
                int mask = faces ? TerrainFaces.mask(cameraX - section.xOffset, cameraY - section.yOffset,
                        cameraZ - section.zOffset) : -1;
                LISTS.section(section, !WORTH.worth() || HISTORY.lately(((HiddenSection) section).chimera$lastSeen()),
                        (TerrainBatches.Parameters) section.getDrawParameters(TerrainLayers.OPAQUE),
                        cutout ? (TerrainBatches.Parameters) section.getDrawParameters(TerrainRenderType.CUTOUT) : null,
                        mask, (float) (section.xOffset - x), (float) (section.yOffset - y),
                        (float) (section.zOffset - z));
            }
        }
        test.upload(LISTS);
    }

    /** Draws an area's part of the open layer, whose buffers are bound; false leaves it to {@link TerrainBatches}. */
    static boolean draws(StaticQueue<RenderSection> sections) {
        if (layer == null) return false;
        // VulkanMod draws the areas in the order they were listed, and skips those without the layer
        while (nextArea < AREAS.size() && AREAS.get(nextArea).sectionQueue != sections) nextArea++;
        if (nextArea == AREAS.size()) return false;
        draw(layer == TerrainLayers.OPAQUE ? HiddenLists.FIRST : HiddenLists.CUTOUT, nextArea++);
        return true;
    }

    private static void draw(int list, int area) {
        int count = LISTS.count(list, area);
        if (count == 0) return;
        if (GpuTimer.ENABLED) GpuTimer.terrainDraws(count);
        Renderer.recordRasterWrite();
        test.draw(Renderer.getCommandBuffer(), list, LISTS.start(list, area), count);
    }

    /** Closes the layer, its state still set: the first one tests the sections and draws the rest of them. */
    public static void close(double x, double y, double z) {
        TerrainRenderType type = layer;
        layer = null;
        if (type == TerrainRenderType.CUTOUT) listed = false;
        if (type == TerrainLayers.OPAQUE && LISTS.sections() > 0) testAndDrawRest(type, x, y, z);
        if (layerSince != 0) cpuNanos += System.nanoTime() - layerSince;
        layerSince = 0;
    }

    private static void testAndDrawRest(TerrainRenderType type, double x, double y, double z) {
        Renderer renderer = Renderer.getInstance();
        MainPass main = renderer.getMainPass();
        VulkanImage depth = main.getDepthAttachment();
        boolean glRows = ChimeraRasterOrientation.boundPassGlOriented();
        Matrix4f clip = new Matrix4f().set(VRenderSystem.getMVP().buffer);
        VkCommandBuffer commands = Renderer.getCommandBuffer();
        renderer.endRenderPass();
        test.record(commands, LISTS.sections(), clip, depth, glRows);
        main.rebindMainTarget();
        renderer.bindGraphicsPipeline(pipeline);
        for (int area = 0; area < AREAS.size(); area++) {
            if (LISTS.count(HiddenLists.REST, area) == 0) continue;
            AREAS.get(area).getDrawBuffers().bindBuffers(commands, pipeline, type, x, y, z);
            draw(HiddenLists.REST, area);
        }
    }

    /**
     * For the GPU timer, since the last call: the render thread's time in the opaque layers, culled or not, and what
     * the frames tested found, on average.
     */
    static String report() {
        if (cpuFrames == 0) return "";
        String line = String.format(Locale.ROOT, "%n  opaque terrain: CPU %.3f ms", cpuNanos / 1e6 / cpuFrames);
        HiddenTest.Counts counts = test == null ? null : test.takeCounts();
        if (counts != null && counts.frames > 0) {
            line += String.format(Locale.ROOT, "; hidden terrain tested in %d of %d frames: %d sections, %d drawn "
                    + "first, %d recovered, %d skipped, %d quads hidden", counts.frames, cpuFrames,
                    counts.tested / counts.frames, counts.first / counts.frames, counts.recovered / counts.frames,
                    counts.skipped / counts.frames, counts.hidden / counts.frames);
        }
        cpuNanos = 0;
        cpuFrames = 0;
        return line;
    }

    /** Lets go of the level's sections. */
    static void release() {
        listed = false;
        LISTS.clear();
        AREAS.clear();
        forget();
    }

    static void cleanUp() {
        release();
        if (test != null) test.close();
        test = null;
    }
}
