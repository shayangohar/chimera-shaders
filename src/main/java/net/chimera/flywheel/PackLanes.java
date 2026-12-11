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
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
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
    /** Records one draw with the pack's program built for it. */
    interface Recorder {
        void record(DrawCall call, PackProgram program);
    }

    private PackLanes() {
    }

    /**
     * Draws each of {@code calls} with the first of {@code lanes} the pack installed whose program builds for its
     * kind of instance; a kind whose program does not build takes the next lane.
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
        boolean installed = false;
        RuntimeException failed = null;
        List<DrawCall> left = calls;
        for (Family lane : lanes) {
            LaneVariants variants = pass.laneVariants(lane);
            if (variants == null) continue;
            installed = true;
            // every program is built before the pack's pass opens: a build may not run inside one
            List<DrawCall> drawn = new ArrayList<>();
            List<PackProgram> programs = new ArrayList<>();
            List<DrawCall> rest = new ArrayList<>();
            for (DrawCall call : left) {
                try {
                    programs.add(variants.get(PackProgram.Kind.of(call.program()),
                            builder -> PackProgram.build(builder, call.program(), terrain(lane))));
                    drawn.add(call);
                } catch (RuntimeException failure) {
                    failed = failure;
                    rest.add(call);
                }
            }
            if (!drawn.isEmpty()) draw(pass, lane, drawn, programs, view, frame, begin, recorder, end);
            left = rest;
            if (left.isEmpty()) return true;
        }
        if (failed != null) {
            throw new IllegalStateException("no lane's program builds for " + left.size() + " draws", failed);
        }
        return installed;
    }

    /** The lanes of Colorwheel's fallback, whose programs read terrain vertices and the camera's own view. */
    static boolean terrain(Family lane) {
        return lane == Family.TERRAIN || lane == Family.WATER || lane == Family.SHADOW_TERRAIN;
    }

    private static void draw(ChimeraMainPass pass, Family lane, List<DrawCall> calls, List<PackProgram> programs,
                             Matrix4fc view, FlywheelEngine.Frame frame, Runnable begin, Recorder recorder,
                             Runnable end) {
        try {
            // the lane's builds are one program, so they read the same images and write the same outputs
            pass.prepareProgramImages(programs.get(0).entity().pipeline());
            GeometryOutputPlan outputs = programs.get(0).entity().outputPlan();
            if (outputs != null && !outputs.requiresDynamicAttachments()) outputs = null;
            // a frame whose targets are not ready draws none of the lane, as its own batches draw none
            if (outputs == null || pass.beginPackFamilyWindow(outputs)) {
                drawOpened(pass, lane, outputs, calls, programs, view, frame, begin, recorder, end);
            }
        } finally {
            pass.releaseWorldStorage();
        }
    }

    /** The draws themselves, with the pack's pass open for {@code outputs}, which this closes. */
    private static void drawOpened(ChimeraMainPass pass, Family lane, GeometryOutputPlan outputs, List<DrawCall> calls,
                                   List<PackProgram> programs, Matrix4fc view, FlywheelEngine.Frame frame,
                                   Runnable begin, Recorder recorder, Runnable end) {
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
            if (outputs != null) pass.endPackFamilyWindow(outputs);
            if (view != null) pass.markWorldDrawn();
        }
    }

    private static void record(Family lane, List<DrawCall> calls, List<PackProgram> programs, Recorder recorder) {
        for (int i = 0; i < calls.size(); i++) {
            GraphicsPipeline pipeline = programs.get(i).entity().pipeline();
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
     * Block models, on the block atlas: what Create's renderers draw with chunk render types. Colorwheel draws them
     * with the pack's terrain and water programs; Iris, outside chunks, as moving blocks through gbuffers_block.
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
        float cutout = cutoutReference(material.cutout());
        if (!blockGeometry(material) || lane == Family.TERRAIN || lane == Family.WATER) return cutout;
        boolean shadow = lane == Family.SHADOW_BLOCK || lane == Family.SHADOW_ENTITIES
                || lane == Family.SHADOW_TERRAIN;
        return shadow && seeThrough(material) ? cutout : Math.max(cutout, 0.1F);
    }

    /** For Flywheel's own cutouts; a tenth for any other. */
    private static float cutoutReference(CutoutShader cutout) {
        if (cutout == CutoutShaders.OFF) return 0;
        if (cutout == CutoutShaders.EPSILON) return 0.01F;
        if (cutout == CutoutShaders.HALF) return 0.5F;
        return 0.1F;
    }
}
