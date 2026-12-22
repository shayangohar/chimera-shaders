// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.engine_room.flywheel.api.material.CutoutShader;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import java.util.ArrayList;
import java.util.List;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.LaneVariants;
import net.chimera.render.LoadWait;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.shaderpack.ColorwheelProgram;
import net.chimera.shaderpack.GeometryOutputPlan;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.joml.Matrix4fStack;
import org.joml.Matrix4fc;

/**
 * Draws instances inside a shader pack's passes with the pack's own programs, each built around Flywheel's vertex
 * stage for the kind of instance it draws ({@link PackProgram}).
 */
final class PackLanes {
    /** Records draws with the pack's programs built for them. */
    interface Recorder {
        /** Has the draw's pipeline created on a worker, if it has none. */
        void expect(DrawCall call, PackProgram program);

        void record(DrawCall call, PackProgram program);
    }

    private PackLanes() {
    }

    /**
     * Draws each of {@code calls} with the first of {@code lanes} the pack installed whose program builds for its
     * kind of instance; a kind whose program does not build takes the next lane. While a program still compiles, its
     * draws wait only as {@link LoadWait} lets them and are otherwise left out: another lane's program would take as
     * long.
     *
     * @param view  the camera's view; null in the shadow pass, which has the light's set and marks no world drawn
     * @param begin runs once the pack's pass is open, before the first draw, and {@code end} after the last
     * @return false when the pack installed none of the lanes
     * @throws IllegalStateException when a kind's program builds in none of them
     */
    static boolean draw(List<Family> lanes, List<DrawCall> calls, Matrix4fc view, FlywheelEngine.Frame frame,
                        Runnable begin, Recorder recorder, Runnable end) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass == null) return false;
        RuntimeException failed = null;
        List<DrawCall> left = calls;
        for (Family lane : lanes) {
            LaneVariants variants = pass.laneVariants(lane);
            if (variants == null) continue;
            // every program is created before the pack's pass opens: that may not happen inside one
            List<DrawCall> drawn = new ArrayList<>();
            List<PackProgram> programs = new ArrayList<>();
            List<DrawCall> rest = new ArrayList<>();
            if (LoadWait.left() > 0) start(variants, lane, left);
            for (DrawCall call : left) {
                try {
                    PackProgram program = awaited(variants, lane, call.program());
                    if (program == null) continue;
                    programs.add(program);
                    drawn.add(call);
                } catch (RuntimeException failure) {
                    failed = failure;
                    rest.add(call);
                }
            }
            if (!drawn.isEmpty() && !pass.inputsReady(lane, programs.get(0).built().pipeline())) {
                rest.addAll(drawn);
            } else if (!drawn.isEmpty()) {
                draw(pass, lane, drawn, programs, view, frame, begin, recorder, end);
            }
            left = rest;
            if (left.isEmpty()) return true;
        }
        if (failed != null) {
            throw new IllegalStateException("no lane's program builds for " + left.size() + " draws", failed);
        }
        return false;
    }

    /** Has the programs {@code calls} will ask for compile side by side, on the first of {@code lanes} installed. */
    static void start(List<Family> lanes, List<DrawCall> calls) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass == null) return;
        for (Family lane : lanes) {
            LaneVariants variants = pass.laneVariants(lane);
            if (variants == null) continue;
            start(variants, lane, calls);
            return;
        }
    }

    private static void start(LaneVariants variants, Family lane, List<DrawCall> calls) {
        for (DrawCall call : calls) {
            try {
                program(variants, lane, call.program(), 0);
            } catch (RuntimeException failure) {
                // the draw meets it too, and takes the next lane
            }
        }
    }

    /** {@link #program}, waiting for the compile as long as the load allows. */
    private static PackProgram awaited(LaneVariants variants, Family lane, ProgramKey key) {
        PackProgram ready = program(variants, lane, key, 0);
        long left = ready == null ? LoadWait.left() : 0;
        if (left == 0) return ready;
        long start = System.nanoTime();
        try {
            return program(variants, lane, key, left);
        } finally {
            LoadWait.spent(System.nanoTime() - start);
        }
    }

    /**
     * {@code key}'s build on {@code lane}, or null while it compiles; a Colorwheel lane's also runs the material's
     * fragment shaders.
     */
    private static PackProgram program(LaneVariants variants, Family lane, ProgramKey key, long patience) {
        return lane.colorwheel() == null ? PackProgram.get(variants, key, terrain(lane), patience)
                : PackProgram.getColorwheel(variants, key, patience);
    }

    /** Whether the pack runs its Colorwheel programs, which it does only with clrwl_gbuffers (Colorwheel mode). */
    static boolean colorwheel() {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        return pass != null && pass.laneVariants(Family.COLORWHEEL) != null;
    }

    /** The lanes whose programs read terrain vertices and the camera's own view. */
    static boolean terrain(Family lane) {
        return lane == Family.TERRAIN || lane == Family.WATER || lane == Family.SHADOW_TERRAIN
                || lane.colorwheel() != null;
    }

    /** The lane of the Colorwheel program a material asks for, in the level or the shadow pass, as Colorwheel picks. */
    static Family colorwheelLane(Material material, boolean shadow) {
        ColorwheelProgram program = switch (material.transparency()) {
            case OPAQUE, CRUMBLING -> shadow ? ColorwheelProgram.SHADOW : ColorwheelProgram.GBUFFERS;
            case ADDITIVE -> shadow ? ColorwheelProgram.SHADOW_ADDITIVE : ColorwheelProgram.GBUFFERS_ADDITIVE;
            case LIGHTNING -> shadow ? ColorwheelProgram.SHADOW_LIGHTNING : ColorwheelProgram.GBUFFERS_LIGHTNING;
            case GLINT -> shadow ? ColorwheelProgram.SHADOW_GLINT : ColorwheelProgram.GBUFFERS_GLINT;
            case TRANSLUCENT, ORDER_INDEPENDENT -> shadow ? ColorwheelProgram.SHADOW_TRANSLUCENT
                    : ColorwheelProgram.GBUFFERS_TRANSLUCENT;
        };
        return Family.of(program);
    }

    private static void draw(ChimeraMainPass pass, Family lane, List<DrawCall> calls, List<PackProgram> programs,
                             Matrix4fc view, FlywheelEngine.Frame frame, Runnable begin, Recorder recorder,
                             Runnable end) {
        // the lane's builds are one program, so they read the same images and write the same outputs
        GraphicsPipeline pipeline = programs.get(0).built().pipeline();
        GeometryOutputPlan outputs = programs.get(0).built().outputPlan();
        // a frame whose targets are not ready draws none of the lane, as its own batches draw none
        pass.drawInFamilyWindow(() -> pass.prepareProgramImages(pipeline),
                outputs != null && outputs.requiresDynamicAttachments() ? outputs : null,
                () -> drawOpened(pass, lane, calls, programs, view, frame, begin, recorder, end));
    }

    /** The draws themselves, with the pack's pass open. */
    private static void drawOpened(ChimeraMainPass pass, Family lane, List<DrawCall> calls, List<PackProgram> programs,
                                   Matrix4fc view, FlywheelEngine.Frame frame, Runnable begin, Recorder recorder,
                                   Runnable end) {
        Matrix4fStack modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        try {
            pass.rebindMainTarget();
            if (view != null) modelView.set(view);
            // instances are placed against the render origin; the pack's stage expects the camera at the origin,
            // and a terrain stage's view is the camera's own, so its position is moved in the stage instead
            if (!terrain(lane)) {
                Vec3 camera = frame.context().camera().getPosition();
                Vec3i origin = frame.renderOrigin();
                modelView.translate((float) (origin.getX() - camera.x), (float) (origin.getY() - camera.y),
                        (float) (origin.getZ() - camera.z));
            }
            RenderSystem.applyModelViewMatrix();
            begin.run();
            try {
                record(lane, calls, programs, recorder);
            } finally {
                end.run();
            }
        } finally {
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
            if (view != null) pass.markWorldDrawn();
        }
    }

    private static void record(Family lane, List<DrawCall> calls, List<PackProgram> programs, Recorder recorder) {
        if (LoadWait.left() > 0) {
            // all of them first, so that they are created side by side while the draws wait
            for (int i = 0; i < calls.size(); i++) recorder.expect(calls.get(i), programs.get(i));
        }
        for (int i = 0; i < calls.size(); i++) {
            GraphicsPipeline pipeline = programs.get(i).built().pipeline();
            // the pack's uniforms for this draw are those of the lane's own models
            if (!ChimeraEntityBridge.beginDraw(lane, pipeline, alphaReference(lane, calls.get(i).material()))) {
                throw new IllegalStateException("the pack's " + lane + " lane is not drawing");
            }
            try {
                recorder.record(calls.get(i), programs.get(i));
            } finally {
                ChimeraEntityBridge.endDraw();
            }
        }
    }

    /**
     * Block models, on the block atlas: what Create's renderers draw with chunk render types, and Iris, outside
     * chunks, draws as moving blocks.
     */
    static boolean blockGeometry(Material material) {
        return material.texture().equals(InventoryMenu.BLOCK_ATLAS);
    }

    /** Translucent blending, which draws after translucent terrain and casts after the pre-translucent copy. */
    static boolean seeThrough(Material material) {
        return material.transparency() == Transparency.TRANSLUCENT
                || material.transparency() == Transparency.ORDER_INDEPENDENT;
    }

    /**
     * The alpha a pack's fragment stage discards below: Flywheel's own cutout's, and at least a tenth for block
     * geometry, as Iris tests moving blocks and, in the shadow pass, solid ones. The terrain and water lanes test as
     * Chimera's terrain layers do, by the cutout alone.
     */
    static float alphaReference(Family lane, Material material) {
        // Colorwheel tests no alpha: the material's own cutout discards in its fragment stage
        if (lane.colorwheel() != null) return 0;
        float cutout = cutoutReference(material.cutout());
        if (!blockGeometry(material) || lane == Family.TERRAIN || lane == Family.WATER) return cutout;
        boolean shadow = lane == Family.SHADOW_BLOCK || lane == Family.SHADOW_ENTITIES
                || lane == Family.SHADOW_TERRAIN;
        return shadow && seeThrough(material) ? cutout : Math.max(cutout, 0.1F);
    }

    /**
     * For Flywheel's own cutouts; a tenth for any other. A mod's own predicate cannot run under a pack, whose fragment
     * stage is the pack's: honouring it would take a fragment build per cutout, as Colorwheel makes.
     */
    private static float cutoutReference(CutoutShader cutout) {
        if (cutout == CutoutShaders.OFF) return 0;
        if (cutout == CutoutShaders.EPSILON) return 0.01F;
        if (cutout == CutoutShaders.HALF) return 0.5F;
        return 0.1F;
    }
}
