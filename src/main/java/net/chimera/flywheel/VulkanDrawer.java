// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// The draw order and texture set-up follow Flywheel's InstancedDrawManager and TextureBinder,
// Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import net.chimera.flywheel.vanilla.DrawnPrograms;
import net.chimera.flywheel.vanilla.GameModelMaterial.Program;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.ChimeraTextures;
import net.chimera.render.EdgeClampedImages;
import net.chimera.render.GpuTimer;
import net.chimera.render.GrownBuffer;
import net.chimera.render.LoadWait;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.render.Uploads;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.shader.ExpectedDraws;
import net.chimera.render.shader.InstancedPasses;
import net.chimera.shaderpack.PackPipelines;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ReceivingLevelScreen;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.resources.model.ModelBakery;
import net.minecraft.resources.ResourceLocation;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.joml.Matrix4fc;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;

/**
 * Draws an engine's instances into VulkanMod's passes, with Flywheel's own material shaders or, while a pack renders
 * the level, the pack's programs ({@link PackLanes}): the terrain, water and shadow ones for block geometry, the
 * entity ones for the game's own entities and the block-entity ones for the rest, as Colorwheel does without
 * programs of its own. Pipelines and their state are VulkanMod's; mesh binds and instanced draws are recorded raw,
 * since its helpers draw one instance.
 */
final class VulkanDrawer implements FlywheelEngine.Drawer, InstancedPasses.Drawer {
    /** What Flywheel and Colorwheel draw with the solids: all but the blending that waits for translucency. */
    private static final Predicate<InstancedDraw> SOLID = draw -> !PackLanes.seeThrough(draw.material);
    private static final Predicate<InstancedDraw> BLOCK_GEOMETRY = draw -> PackLanes.blockGeometry(draw.material);
    private static final Predicate<InstancedDraw> UNORDERED =
            draw -> draw.material.transparency() == Transparency.ORDER_INDEPENDENT;
    /** The lane that stands in for each of the others, so the one a pack has to install. */
    static final Family STAND_IN = Family.BLOCK;
    /** The game's entity models that blend, which a pack's separateEntityDraws holds back. */
    private static final Group BLENDED = new Group(SOLID.and(drawnBy(Program.ENTITY_TRANSLUCENT)),
            List.of(Family.ENTITY_TRANSLUCENT, Family.ENTITY, STAND_IN));
    /** The opaque pass's draws; gbuffers_block stands in for a terrain program that does not build. */
    static final List<Group> SOLIDS = List.of(
            new Group(SOLID.and(BLOCK_GEOMETRY), List.of(Family.TERRAIN, STAND_IN)),
            new Group(SOLID.and(drawnBy(Program.BLOCK_ENTITY)), List.of(STAND_IN)),
            new Group(SOLID.and(drawnBy(Program.ENTITY)), List.of(Family.ENTITY, STAND_IN)), BLENDED);

    record Group(Predicate<InstancedDraw> draws, List<Family> lanes) {
    }

    private static Predicate<InstancedDraw> drawnBy(Program program) {
        return draw -> !PackLanes.blockGeometry(draw.material) && PackLanes.program(draw.material) == program;
    }

    private final UniformBlock block = new UniformBlock();
    private final GameUniforms uniforms = new GameUniforms(block);
    private final List<SlotData<GrownBuffer>> slots = new ArrayList<>();
    /** Every slot's meshes, staged to plain device memory on any GPU, since they change seldom. */
    private final MeshBuffers<GrownBuffer> meshes = new MeshBuffers<>(() -> new GrownBuffer(true));
    private final Uploads uploads = new Uploads();
    private final InstanceCulling culling = new InstanceCulling();
    private final FirstBlockEntities first = new FirstBlockEntities();
    /** The current slot is laid out for culling, and the pass is still to be recorded. */
    private boolean cullDue;
    /** This frame's opaque draws come through the cull lists. */
    private boolean listing;
    /** The frame drawn under a pack that its translucent pass has still to draw from; null once it has. */
    private FlywheelEngine.Frame translucent;
    /** The see-through casters the shadow pass has still to draw after its pre-translucent copy; null once drawn. */
    private SeeThrough seeThrough;
    /** The slot holding the copy of the frame last prepared, with or without a pack; null when it has nothing. */
    private SlotData<GrownBuffer> current;

    VulkanDrawer() {
        DrawnPrograms.reset();
    }

    @Override
    public boolean motion() {
        return PackPipelines.drawsMotion() && underPack();
    }

    @Override
    public void prepare(FlywheelEngine.Frame frame) {
        Programs.follow(FlywheelSettings.current());
        DrawnPrograms.settle();
        if (frame.instancers().motion()) block.keepLastClocks(frame.embeddings().previousOffset());
        // every frame, so the next one's "previous frame" values are this one's
        uniforms.write(frame.context(), frame.renderOrigin());
        translucent = null;
        seeThrough = null;
        cullDue = false;
        listing = false;
        current = frame.draws().isEmpty() ? null : sync(frame);
        if (!packLevel()) return;
        // every frame, or a load would last until the first part came into view; shadow programs wait in it too
        LoadWait.GAME.frame(Minecraft.getInstance().screen instanceof ReceivingLevelScreen, System.nanoTime());
        if (current == null) return;
        InstancedPasses.set(this);
        // the level's take longest, and the shadow pass waits for its own first
        if (underPack() && LoadWait.GAME.left() > 0) {
            SOLIDS.forEach(group -> byLanes(group.lanes, calls(frame, group.draws), false).forEach(PackLanes::start));
        }
    }

    @Override
    public void draw(FlywheelEngine.Frame frame) {
        timed("instances", () -> drawLevel(frame));
    }

    @Override
    public void cull(FlywheelEngine.Frame frame, ShadowCullingFrustum volume) {
        if (!cullDue || current == null) return;
        cullDue = false;
        culling.record(Renderer.getCommandBuffer(), current, frame, volume);
    }

    /** Whether {@code draw}'s instances come through the cull lists: opaque, of a type with a cull pass. */
    private boolean listed(InstancedDraw draw) {
        return listing && draw.instancer.culled && !PackLanes.seeThrough(draw.material);
    }

    /** The lists were never filled this frame: every draw goes back to drawing all its instances. */
    private void unlist(FlywheelEngine.Frame frame) {
        listing = false;
        cullDue = false;
        for (int i = 0; i < frame.draws().size(); i++) {
            current.writeDraw(i, frame.draws().get(i), frame.draws().get(i).material, false);
        }
        upload(current);
    }

    /** Whether this frame culls: under a pack, where culling applies. */
    private static boolean cullable() {
        return underPack() && InstancedPasses.culls();
    }

    private static void timed(String name, Runnable body) {
        GpuTimer.push(name);
        try {
            body.run();
        } finally {
            GpuTimer.pop(name);
        }
    }

    private void drawLevel(FlywheelEngine.Frame frame) {
        if (underPack()) first.prepare(List.of(Family.BLOCK), frame.context().modelView());
        if (current == null) return;
        if (!underPack()) {
            // a pack that turned itself off since the frame was laid out left the lists unfilled
            if (cullDue) unlist(frame);
            // as Flywheel orders them: everything else first, then what asked for order-independent blending
            List<DrawCall> calls = calls(frame, UNORDERED.negate());
            calls.addAll(calls(frame, UNORDERED));
            drawPlain(calls);
            return;
        }
        if (cullDue) {
            // no shadow pass culled this frame, so the view alone is culled here; each lane reopens its pass
            Renderer.getInstance().endRenderPass(Renderer.getCommandBuffer());
            cull(frame, ShadowCullingFrustum.none());
        }
        translucent = frame;
        Matrix4fc view = frame.context().modelView();
        for (Group group : SOLIDS) {
            if (group == BLENDED && ChimeraRenderer.packSeparatesEntityDraws()) continue;
            drawPack(group.lanes, calls(frame, group.draws), view, false);
        }
    }

    /** A pack draws the level only; a scene in a screen is drawn as without one. */
    private static boolean packLevel() {
        return FlywheelBackend.packLoaded() && ChimeraEntityBridge.renderingLevel();
    }

    /**
     * Whether the pack draws the level's instances. One with no program for block entities, with only shadow and post
     * passes say, does not: like the game's own draws, they then go to the world's image, which the post passes read.
     */
    private static boolean underPack() {
        return packLevel() && PackLanes.installed(STAND_IN);
    }

    /** The frame's draws {@code wanted} whose mesh has something to draw. */
    private static List<DrawCall> calls(FlywheelEngine.Frame frame, Predicate<InstancedDraw> wanted) {
        List<DrawCall> calls = new ArrayList<>();
        for (int i = 0; i < frame.draws().size(); i++) {
            InstancedDraw draw = frame.draws().get(i);
            if (wanted.test(draw) && draw.mesh.drawable()) calls.add(DrawCall.of(i, draw));
        }
        return calls;
    }

    @Override
    public void drawHeld() {
        FlywheelEngine.Frame frame = translucent;
        if (frame == null || !underPack() || !ChimeraRenderer.packSeparatesEntityDraws()) return;
        timed("instances held", () -> laterPass(() -> drawPack(BLENDED.lanes, calls(frame, BLENDED.draws),
                frame.context().modelView(), false)));
    }

    @Override
    public void drawTranslucent() {
        FlywheelEngine.Frame frame = translucent;
        translucent = null;
        // a pack that turned itself off since the opaque draw has no pass left to draw in
        if (frame == null || !underPack()) return;
        Matrix4fc view = frame.context().modelView();
        Predicate<InstancedDraw> seeThrough = SOLID.negate();
        timed("instances translucent", () -> laterPass(() -> {
            // gbuffers_block stands in for gbuffers_water, as Iris draws moving blocks
            drawPack(List.of(Family.WATER, Family.BLOCK), calls(frame, seeThrough.and(BLOCK_GEOMETRY)), view, false);
            drawPack(List.of(Family.BLOCK_TRANSLUCENT, Family.BLOCK),
                    calls(frame, seeThrough.and(BLOCK_GEOMETRY.negate())), view, false);
        }));
    }

    @Override
    public void drawShadowCasters(FlywheelEngine.Frame frame, InstancedPasses.Casters casters) {
        if (casters.gameBlockEntities()) first.prepare(List.of(Family.SHADOW_BLOCK, Family.SHADOW_ENTITIES), null);
        if (current == null) return;
        // inside the shadow pass nothing can be culled any more
        if (cullDue) unlist(frame);
        Predicate<InstancedDraw> cast = draw -> casts(draw, casters);
        timed("instance casters", () -> drawCasters(frame, cast.and(SOLID)));
        seeThrough = new SeeThrough(frame, cast.and(SOLID.negate()));
    }

    /** An entity's instances cast as entities do, a chest aboard a contraption included; the rest as block entities. */
    private static boolean casts(InstancedDraw draw, InstancedPasses.Casters casters) {
        if (PackLanes.program(draw.material) != Program.BLOCK_ENTITY) return casters.gameEntities();
        if (draw.entity()) return casters.entities();
        return draw.gameModel() ? casters.gameBlockEntities() : casters.blockEntities();
    }

    @Override
    public void drawSeeThroughShadowCasters() {
        SeeThrough later = seeThrough;
        seeThrough = null;
        if (later != null) {
            timed("instance casters translucent", () -> laterPass(() -> drawCasters(later.frame, later.cast)));
        }
    }

    /**
     * Block geometry casts with shadow, or else with shadow_entities as the switch off casts moving blocks; entities
     * cast with shadow_entities, block entities with shadow_block. A pack with none of them casts no shadow.
     */
    private void drawCasters(FlywheelEngine.Frame frame, Predicate<InstancedDraw> wanted) {
        drawPack(List.of(Family.SHADOW_TERRAIN, Family.SHADOW_ENTITIES, Family.SHADOW_BLOCK),
                calls(frame, wanted.and(BLOCK_GEOMETRY)), null, true);
        Predicate<InstancedDraw> rest = wanted.and(BLOCK_GEOMETRY.negate());
        Predicate<InstancedDraw> entity = InstancedDraw::entity;
        drawPack(List.of(Family.SHADOW_ENTITIES, Family.SHADOW_BLOCK), calls(frame, rest.and(entity)), null, true);
        drawPack(List.of(Family.SHADOW_BLOCK, Family.SHADOW_ENTITIES), calls(frame, rest.and(entity.negate())),
                null, true);
    }

    /** Casters kept for after the shadow pass's pre-translucent copy. */
    private record SeeThrough(FlywheelEngine.Frame frame, Predicate<InstancedDraw> cast) {
    }

    /** A pass outside Flywheel's own hook, where a failure has nobody else to catch it. */
    private void laterPass(Runnable pass) {
        try {
            pass.run();
        } catch (RuntimeException | LinkageError failure) {
            translucent = null;
            seeThrough = null;
            FlywheelBackend.demote(failure instanceof RuntimeException runtime ? runtime
                    : new IllegalStateException("Flywheel's API is not the one Chimera was built for", failure));
        }
    }

    /** Copies the frame into the slot shared by the shadow and level draws. */
    private SlotData<GrownBuffer> sync(FlywheelEngine.Frame frame) {
        int index = Renderer.getCurrentFrame();
        while (slots.size() <= index) slots.add(new SlotData<>(GrownBuffer::new));
        SlotData<GrownBuffer> slot = slots.get(index);
        boolean cull = cullable();
        listing = cull;
        if (cull) culling.layOut(slot, frame.instancers());
        slot.sync(block, frame.instancers(), frame.embeddings(), frame.light(),
                cull ? InstanceCulling.listWords(frame.instancers()) : 0, this::listed);
        cullDue = cull;
        meshes.sync(frame.instancers().meshes);
        upload(slot);
        return slot;
    }

    /** Copies what the CPU wrote for {@code slot} and the meshes to the GPU's memory, where it is staged. */
    private void upload(SlotData<GrownBuffer> slot) {
        slot.buffers().forEach(buffer -> buffer.upload(uploads));
        meshes.buffers().forEach(buffer -> buffer.upload(uploads));
        uploads.submit();
    }

    /** With Flywheel's own programs, into whatever VulkanMod is drawing to. */
    private void drawPlain(List<DrawCall> calls) {
        begin();
        try {
            for (DrawCall call : calls) {
                Programs.Program program = Programs.get(call.program());
                record(call, program.buffers(), program.pipeline(), false, false, false);
            }
        } finally {
            end();
        }
    }

    /** As the other {@code drawPack}, each draw first trying its material's Colorwheel lane. */
    private void drawPack(List<Family> lanes, List<DrawCall> calls, Matrix4fc view, boolean shadow) {
        byLanes(lanes, calls, shadow).forEach((tried, some) -> drawPack(tried, some, view));
    }

    /** {@code calls} by the lanes they try in turn: the material's Colorwheel one, if any, then {@code lanes}. */
    private static Map<List<Family>, List<DrawCall>> byLanes(List<Family> lanes, List<DrawCall> calls,
                                                             boolean shadow) {
        if (calls.isEmpty() || !PackLanes.colorwheel()) return Map.of(lanes, calls);
        Map<Family, List<DrawCall>> byLane = new LinkedHashMap<>();
        for (DrawCall call : calls) {
            Family own = PackLanes.gameModel(call.material()) ? null
                    : PackLanes.colorwheelLane(call.material(), shadow);
            byLane.computeIfAbsent(own, lane -> new ArrayList<>()).add(call);
        }
        Map<List<Family>, List<DrawCall>> byLanes = new LinkedHashMap<>();
        byLane.forEach((lane, some) -> {
            List<Family> tried = new ArrayList<>(lanes);
            if (lane != null) tried.add(0, lane);
            byLanes.put(tried, some);
        });
        return byLanes;
    }

    /** With the pack's programs, in its pass. */
    private void drawPack(List<Family> lanes, List<DrawCall> calls, Matrix4fc view) {
        PackLanes.draw(lanes, calls, view, this::begin, new PackLanes.Recorder() {
            @Override
            public void expect(DrawCall call, PackProgram program, boolean atDepth) {
                state(call.material(), atDepth);
                ExpectedDraws.ready(program.built().pipeline());
            }

            @Override
            public boolean record(DrawCall call, PackProgram program, boolean atDepth) {
                // the casters are drawn with no view of their own
                return VulkanDrawer.this.record(call, program.buffers(), program.built().pipeline(), true,
                        view == null, atDepth);
            }
        }, this::end);
    }

    /** Binds the meshes and the game's overlay and light textures for the draws that follow. */
    private void begin() {
        MaterialState.triangles();
        // whatever drew last may have left another unit behind
        RenderSystem.activeTexture(GL13.GL_TEXTURE0);
        GameRenderer game = Minecraft.getInstance().gameRenderer;
        game.overlayTexture().setupOverlayColor();
        game.lightTexture().turnOnLightLayer();
        VTextureSelector.bindTexture(Programs.OVERLAY_UNIT,
                ChimeraTextures.imageOrWhite(RenderSystem.getShaderTexture(1)));
        VTextureSelector.bindTexture(Programs.LIGHT_UNIT,
                ChimeraTextures.imageOrWhite(RenderSystem.getShaderTexture(2)));
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VK10.vkCmdBindVertexBuffers(Renderer.getCommandBuffer(), 0, stack.longs(meshes.vertices.buffer().getId()),
                    stack.longs(0));
            VK10.vkCmdBindIndexBuffer(Renderer.getCommandBuffer(), meshes.indices.buffer().getId(), 0,
                    VK10.VK_INDEX_TYPE_UINT32);
        }
    }

    private void end() {
        MaterialState.reset();
        GameRenderer game = Minecraft.getInstance().gameRenderer;
        game.overlayTexture().teardownOverlayColor();
        game.lightTexture().turnOffLightLayer();
    }

    /**
     * A {@code pack}'s program samples the breaking overlay as its texture; Flywheel's own has a unit for it. A
     * listed draw counts its instances from the cull pass, the shadow pass's for a caster. Under a pack the draw is
     * left out until the driver has compiled its pipeline, or waits for that while the world or pack loads.
     *
     * @return whether it drew
     */
    private boolean record(DrawCall call, List<UBO> buffers, GraphicsPipeline pipeline, boolean pack, boolean shadow,
                           boolean atDepth) {
        Programs.attach(buffers, current);
        current.draws.offset(call.index() * SlotData.DRAW_STEP);
        Material material = call.material();
        state(material, atDepth);
        boolean ready = !pack || ExpectedDraws.ready(pipeline);
        if (!ready && LoadWait.GAME.left() == 0) {
            DrawnPrograms.note(material, false);
            return false;
        }
        TextureManager textures = Minecraft.getInstance().getTextureManager();
        ResourceLocation stage = call.breaking() == DrawCall.WHOLE ? null
                : ModelBakery.BREAKING_LOCATIONS.get(call.breaking());
        AbstractTexture texture = textures.getTexture(stage != null && pack ? stage : material.texture());
        texture.setFilter(material.blur(), material.mipmap());
        VulkanImage image = ChimeraTextures.imageOrWhite(texture.getId());
        // setFilter has VulkanMod repeat it, and Flywheel's shader does not clamp as the game's shadow one does
        if (EdgeClampedImages.contains(image)) image.updateTextureSampler(material.blur(), true, material.mipmap());
        VTextureSelector.bindTexture(Programs.DIFFUSE_UNIT, image);
        if (stage != null) {
            VTextureSelector.bindTexture(Programs.CRUMBLING_UNIT,
                    ChimeraTextures.imageOrWhite(textures.getTexture(stage).getId()));
        }
        Renderer renderer = Renderer.getInstance();
        long start = ready ? 0 : System.nanoTime();
        renderer.bindGraphicsPipeline(pipeline);
        if (!ready) LoadWait.GAME.spent(System.nanoTime() - start);
        renderer.uploadAndBindUBOs(pipeline);
        if (call.breaking() == DrawCall.WHOLE && listed(call.draw())) {
            VK10.vkCmdDrawIndexedIndirect(Renderer.getCommandBuffer(), current.drawCommands.buffer().getId(),
                    culling.commandOffset(call.index(), shadow), 1, InstanceCulling.COMMAND_BYTES);
        } else {
            MeshPool.Entry mesh = call.draw().mesh;
            VK10.vkCmdDrawIndexed(Renderer.getCommandBuffer(), mesh.mesh.indexCount(), call.instances(),
                    mesh.firstIndex(), mesh.baseVertex(), call.firstInstance());
        }
        Renderer.recordRasterWrite();
        DrawnPrograms.note(material, true);
        return true;
    }

    /** The material's state; {@code atDepth} to draw only where the depth is already the part's. */
    private static void state(Material material, boolean atDepth) {
        MaterialState.apply(material);
        if (atDepth) RenderSystem.depthFunc(GL11.GL_EQUAL);
    }

    @Override
    public void drawCrumbling(FlywheelEngine.Frame frame, List<Engine.CrumblingBlock> blocks) {
        if (current == null) return;
        List<DrawCall> calls = Crumbling.calls(frame, blocks, current);
        if (calls.isEmpty()) return;
        upload(current);
        if (underPack()) {
            // a pack without a program for the overlay draws none over instances
            calls.stream().collect(Collectors.groupingBy(call -> call.draw().gameModel())).forEach((game, some) ->
                    drawPack(game ? List.of(Family.DAMAGED_BLOCK)
                            : List.of(Family.COLORWHEEL_DAMAGED_BLOCK, Family.DAMAGED_BLOCK), some,
                            frame.context().modelView()));
        } else {
            drawPlain(calls);
        }
    }

    @Override
    public void delete() {
        InstancedPasses.clear(this);
        culling.close();
        for (SlotData<GrownBuffer> slot : slots) slot.buffers().forEach(GrownBuffer::free);
        meshes.free();
        block.free();
    }
}
