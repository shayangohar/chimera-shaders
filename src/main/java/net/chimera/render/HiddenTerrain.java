// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.render.DepthFirst.Turn;
import net.chimera.render.vertex.TerrainFaces;
import net.chimera.shaderpack.PackDevice;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.vulkanmod.Initializer;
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
 * Leaves the main view's opaque terrain undrawn where other terrain hides it, in the frames {@link #plan planned} so.
 * The first layer draws what was seen lately, tests every section against the depth that leaves ({@link HiddenTest}),
 * and draws the rest the test finds; the cutout layer follows the same test. Where the terrain goes depth first, both
 * draw depth alone, and the colours then come in one go. What is known from earlier frames only orders the work: a
 * section is left out for this frame's depth alone. Render thread only.
 */
public final class HiddenTerrain {
    /** The frames in a row before what earlier ones saw is of use. */
    static final int WARM_UP = 8;
    /** Leaves the hidden out wherever it may, however long it takes, to look at. */
    static final boolean ALWAYS = Boolean.getBoolean("chimera.hiddenTerrain.always");

    /**
     * How a frame's terrain draws: with the pipeline {@code whole}, or {@code depth} for its depth alone, which may be
     * null, and with the hidden left out if {@code culls}. {@code placed} measures a pack's program, for which a frame
     * is tested where the program has to be measured again, or is null.
     */
    private record Plan(GraphicsPipeline whole, GraphicsPipeline depth, boolean culls, PlacedCheck placed) {}

    private static final List<ChunkArea> AREAS = new ArrayList<>();
    private static final HiddenHistory HISTORY = new HiddenHistory();
    private static final HiddenWorth WORTH = new HiddenWorth();
    private static HiddenTest test;
    private static boolean failed;
    /** Null while the frame's terrain draws as ever. */
    private static Plan plan;
    /** The frame's opaque layers, once listed. */
    private static HiddenLists lists;
    /** Whether they leave anything out before the test. */
    private static boolean culled;
    /** Whether the frame has drawn a view; another in the same frame, such as a mirror's, draws as ever. */
    private static boolean viewed;
    // the layer drawing from the lists; null for none
    private static TerrainRenderType layer;
    private static GraphicsPipeline pipeline;
    private static int nextArea;
    /** What a check draws: one of so many parts of each list. */
    private static int part;
    private static int parts = 1;
    private static int drawn;
    // the last frame's camera
    private static double lastX;
    private static double lastY;
    private static double lastZ;
    private static int lastEntity;
    private static CameraType lastType;
    private static boolean cut;
    private static long readNanos;

    private HiddenTerrain() {}

    /** Reads what the frame slot's last tests found, whose fence has passed. */
    static void beginFrame() {
        viewed = false;
        layer = null;
        lists = null;
        plan = null;
        // else they would keep a level alive that has gone
        AREAS.clear();
        ResumedVariants.beginFrame(wanted());
        // what was seen before frames that left nothing out says little of now
        if (!culled) HISTORY.forget();
        culled = false;
        if (test == null) return;
        long since = TerrainCpu.now();
        int hidden = test.collect(HISTORY);
        readNanos += TerrainCpu.now() - since;
        if (hidden >= 0) WORTH.found(hidden, integrated() ? HiddenWorth.INTEGRATED : HiddenWorth.DISCRETE);
    }

    static boolean integrated() {
        return DeviceManager.deviceProperties.deviceType() == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
    }

    /** Whether what is hidden is to be left out where that is possible and faster. */
    static boolean wanted() {
        return ChimeraConfig.get().hiddenTerrainCulling() && !failed && drawsIndirect();
    }

    private static boolean drawsIndirect() {
        return Initializer.CONFIG.indirectDraw && supported();
    }

    /**
     * Whether VulkanMod draws terrain from a buffer on this card, which it does on none of Intel's, and such a draw may
     * carry its section's place.
     */
    public static boolean supported() {
        return DeviceManager.supportsFastIndirectDraw()
                && PackDevice.current().features().contains("drawIndirectFirstInstance");
    }

    /** Whether enough is hidden for that to be worth a trial. */
    static boolean pays() {
        return ALWAYS || WORTH.worth();
    }

    /** Whether the view became another since the last call. */
    static boolean takeCut() {
        boolean taken = cut;
        cut = false;
        return taken;
    }

    /** Sets how the frame's terrain draws ({@link Plan}); without this it draws as ever. */
    static void plan(GraphicsPipeline whole, GraphicsPipeline depth, boolean culls, PlacedCheck placed) {
        plan = new Plan(whole, depth, culls, placed);
    }

    /** Whether the terrain drawn in this frame was left out where hidden. */
    static boolean culled() {
        return culled;
    }

    /** Whether the frame's layers draw from lists here. */
    static boolean listed() {
        return lists != null;
    }

    /** The check about to run draws one of {@code parts} of the layer's commands. */
    static void drawPart(int part, int parts) {
        HiddenTerrain.part = part;
        HiddenTerrain.parts = parts;
    }

    /** How many commands the last turn drew. */
    static int commands() {
        return drawn;
    }

    /** Opens a layer of any view or turn, its state set and {@code program} about to be bound. */
    public static void open(GraphicsPipeline program, TerrainRenderType type, StaticQueue<ChunkArea> areas,
                            double x, double y, double z) {
        layer = null;
        drawn = 0;
        if (plan == null || !lists(type)) return;
        Turn turn = DepthFirst.turn();
        if (!turn.checks()) drawPart(0, 1);
        if (type == TerrainLayers.OPAQUE && (turn == Turn.ONLY || turn == Turn.DEPTH)) {
            lists = !viewed && serves(program) && ready() && tests(x, y, z) ? list(areas, x, y, z) : null;
            viewed = true;
        }
        if (lists == null || program != plan.whole && program != plan.depth) return;
        layer = type;
        pipeline = program;
        nextArea = 0;
    }

    /** Whether the draws are the main view's, and of an opaque layer. */
    private static boolean lists(TerrainRenderType type) {
        return (type == TerrainLayers.OPAQUE || type == TerrainRenderType.CUTOUT) && TerrainLayers.drawn(type)
                && !ChimeraRenderer.shadowPassActive() && !ShadowSectionQueue.active();
    }

    private static boolean tests(double x, double y, double z) {
        if (moved(x, y, z)) {
            HISTORY.forget();
            test.release();
            cut = true;
        }
        return plan.culls || plan.placed != null && plan.placed.wanted() || WORTH.looks();
    }

    /** Whether the view is another than the last frame's: a teleport, a respawn, another entity or perspective. */
    private static boolean moved(double x, double y, double z) {
        Minecraft minecraft = Minecraft.getInstance();
        Entity entity = minecraft.getCameraEntity();
        int id = entity == null ? 0 : entity.getId();
        CameraType type = minecraft.options.getCameraType();
        boolean moved = id != lastEntity || type != lastType
                || Vector3d.distance(x, y, z, lastX, lastY, lastZ) > DlssHistory.CUT_DISTANCE;
        lastX = x;
        lastY = y;
        lastZ = z;
        lastEntity = id;
        lastType = type;
        return moved;
    }

    /** Whether the layer's draws with {@code program}, as things are set up, may be split round a test. */
    private static boolean serves(GraphicsPipeline program) {
        return (program == plan.whole || program == plan.depth)
                && VRenderSystem.depthTest && VRenderSystem.depthMask && VRenderSystem.depthFun == GL_LEQUAL
                && !PipelineState.blendInfo.enabled && !ChimeraRenderer.packDisablesFrustumCulling()
                && drawsToMainDepth();
    }

    /**
     * Whether the render pass open now can be left and entered again through the main pass, which then sets a viewport
     * over the whole target: the test takes boxes to pixels by that.
     */
    private static boolean drawsToMainDepth() {
        Framebuffer bound = ChimeraMainPass.boundFramebuffer();
        MainPass main = Renderer.getInstance().getMainPass();
        if (bound == null || bound.getDepthAttachment() == null
                || bound.getDepthAttachment() != main.getDepthAttachment()
                || bound.getColorAttachment() != main.getColorAttachment()) {
            return false;
        }
        int width = Renderer.getViewportBox(2);
        int height = Renderer.getViewportBox(3);
        return Renderer.getViewportBox(0) == 0 && Renderer.getViewportBox(1) == 0
                && (width == bound.getWidth() && height == bound.getHeight()
                || width == Vulkan.getSwapChain().getWidth() && height == Vulkan.getSwapChain().getHeight());
    }

    private static boolean ready() {
        if (test != null) return true;
        try {
            test = new HiddenTest();
        } catch (RuntimeException failure) {
            fail(failure);
        }
        return test != null;
    }

    private static void fail(RuntimeException failure) {
        failed = true;
        ChimeraMod.LOGGER.warn("[chimera] hidden terrain culling off", failure);
    }

    /** Lists the frame's opaque layers and hands them to the test; null leaves them to {@link TerrainBatches}. */
    private static HiddenLists list(StaticQueue<ChunkArea> areas, double x, double y, double z) {
        long since = TerrainCpu.now();
        int sections = 0;
        for (int i = 0; i < areas.size(); i++) sections += areas.get(i).sectionQueue.size();
        // with nothing known all would be held back, be found seen, and then draw first for frames; and depth drawn
        // apart needs the turn that brings what is held back
        boolean culls = plan.culls && HISTORY.known()
                && (DepthFirst.turn() == Turn.ONLY || DepthFirst.takes(Turn.REST));
        try {
            HiddenLists lists = test.lists(sections);
            boolean cutout = TerrainLayers.drawn(TerrainRenderType.CUTOUT);
            int radius = WorldRenderer.getInstance().getRenderDistance() * 16;
            for (int i = 0; i < areas.size(); i++) {
                ChunkArea area = areas.get(i);
                AREAS.add(area);
                lists.area();
                list(lists, area.sectionQueue, culls, cutout, radius, x, y, z);
            }
            VulkanImage depth = Renderer.getInstance().getMainPass().getDepthAttachment();
            test.upload(depth.width, depth.height);
            TerrainCpu.step(TerrainCpu.Step.COMMANDS, since);
            culled = culls;
            return lists;
        } catch (RuntimeException failure) {
            fail(failure);
            return null;
        }
    }

    private static void list(HiddenLists lists, StaticQueue<RenderSection> sections, boolean culls, boolean cutout,
                             int radius, double x, double y, double z) {
        boolean faces = TerrainBatches.cullsFaces(TerrainLayers.OPAQUE);
        int eyeX = (int) Math.floor(x);
        int eyeY = (int) Math.floor(y);
        int eyeZ = (int) Math.floor(z);
        int size = sections.size();
        for (int i = 0; i < size; i++) {
            RenderSection section = sections.get(i);
            if (!TerrainBatches.withinDistance(x - section.xOffset, y - section.yOffset, z - section.zOffset,
                    radius)) continue;
            int mask = faces ? TerrainFaces.mask(eyeX - section.xOffset, eyeY - section.yOffset,
                    eyeZ - section.zOffset) : TerrainFaces.ALL;
            lists.section(section, !culls || HISTORY.lately(((HiddenSection) section).chimera$lastSeen()),
                    (TerrainBatches.Parameters) section.getDrawParameters(TerrainLayers.OPAQUE),
                    cutout ? (TerrainBatches.Parameters) section.getDrawParameters(TerrainRenderType.CUTOUT) : null,
                    mask, section.xOffset, section.yOffset, section.zOffset);
        }
        TerrainCpu.drew(size, 0, 0);
    }

    /** Draws an area's part of the open layer, whose buffers are bound; false leaves it to {@link TerrainBatches}. */
    static boolean draws(StaticQueue<RenderSection> sections) {
        Turn turn = DepthFirst.turn();
        // nothing was held back from a layer that isn't listed
        if (layer == null) return turn == Turn.REST;
        // VulkanMod draws the areas in the order they were listed, and skips those without the layer
        while (nextArea < AREAS.size() && AREAS.get(nextArea).sectionQueue != sections) nextArea++;
        if (nextArea == AREAS.size()) return false;
        int list = listOf(turn, layer == TerrainLayers.OPAQUE);
        if (list >= 0) draw(list, nextArea);
        nextArea++;
        return true;
    }

    /** What {@code turn} draws of a layer, or -1 for nothing. */
    static int listOf(Turn turn, boolean opaque) {
        return switch (turn) {
            case ONLY, DEPTH -> opaque ? HiddenLists.FIRST : HiddenLists.CUTOUT;
            case REST -> opaque ? HiddenLists.REST : -1;
            case COLOUR, CHECK_COLOUR -> opaque ? HiddenLists.WHOLE : HiddenLists.CUTOUT;
            case CHECK_DEPTH -> -1;
        };
    }

    private static void draw(int list, int area) {
        int start = lists.start(list, area);
        int end = start + lists.count(list, area);
        if (parts > 1) {
            long all = lists.count(list);
            start = (int) Math.max(start, all * part / parts);
            end = (int) Math.min(end, all * (part + 1) / parts);
        }
        if (start >= end) return;
        drawn += end - start;
        if (GpuTimer.ENABLED) GpuTimer.terrainDraws(end - start);
        TerrainCpu.drew(0, end - start, 1);
        Renderer.recordRasterWrite();
        test.draw(Renderer.getCommandBuffer(), list, start, end - start);
    }

    /** Closes the layer, its state still set: the first turn of the opaque one tests the sections. */
    public static void close(double x, double y, double z) {
        TerrainRenderType type = layer;
        layer = null;
        Turn turn = DepthFirst.turn();
        if (type != TerrainLayers.OPAQUE || turn != Turn.ONLY && turn != Turn.DEPTH || lists.sections() == 0) return;
        boolean rebind = test(x, y, z);
        // a layer drawn apart has its next turn for that
        if (turn == Turn.ONLY) drawRest(type, rebind, x, y, z);
    }

    /** Leaves the pass for the test and enters it again. Returns whether another program's descriptors are bound. */
    private static boolean test(double x, double y, double z) {
        Renderer renderer = Renderer.getInstance();
        MainPass main = renderer.getMainPass();
        VulkanImage depth = main.getDepthAttachment();
        boolean rebind = plan.placed != null
                && plan.placed.measure(lists, AREAS, x, y, z, depth.width, depth.height);
        HiddenTest.View view = new HiddenTest.View(new Matrix4f().set(VRenderSystem.getMVP().buffer), x, y, z,
                ChimeraRasterOrientation.boundPassGlOriented(),
                plan.placed == null ? HiddenTest.MARGIN : plan.placed.margin(), DepthFirst.takes(Turn.COLOUR),
                culled);
        renderer.endRenderPass();
        test.record(Renderer.getCommandBuffer(), view, depth);
        main.rebindMainTarget();
        return rebind;
    }

    private static void drawRest(TerrainRenderType type, boolean rebind, double x, double y, double z) {
        if (lists.count(HiddenLists.REST) == 0) return;
        Renderer renderer = Renderer.getInstance();
        renderer.bindGraphicsPipeline(pipeline);
        if (rebind) renderer.uploadAndBindUBOs(pipeline);
        for (int area = 0; area < AREAS.size(); area++) {
            if (lists.count(HiddenLists.REST, area) == 0) continue;
            AREAS.get(area).getDrawBuffers().bindBuffers(Renderer.getCommandBuffer(), pipeline, type, x, y, z);
            draw(HiddenLists.REST, area);
        }
    }

    /** For the GPU timer: what the frames tested since the last call found, on average. */
    static String report() {
        HiddenTest.Counts counts = test == null ? null : test.takeCounts();
        if (counts == null || counts.frames == 0) return "";
        int frames = counts.frames;
        String line = String.format(Locale.ROOT, "%n  hidden terrain, in the %d frames tested: %d sections, %d drawn "
                + "first, %d recovered, %d skipped; %d quads hidden; results read in %.3f ms", frames,
                counts.tested / frames, (counts.tested - counts.recovered - counts.skipped) / frames,
                counts.recovered / frames, counts.skipped / frames, counts.hidden / frames,
                readNanos / 1e6 / frames);
        readNanos = 0;
        return line;
    }

    /** Lets go of the level's sections. */
    static void release() {
        layer = null;
        lists = null;
        plan = null;
        AREAS.clear();
        WORTH.restart();
        HISTORY.forget();
        if (test != null) test.release();
    }

    static void cleanUp() {
        release();
        if (test != null) test.close();
        test = null;
    }
}
