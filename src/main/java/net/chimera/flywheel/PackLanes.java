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
 * Draws instances inside a shader pack's passes with the pack's own block-entity programs, each built around
 * Flywheel's vertex stage for the kind of instance it draws ({@link PackProgram}).
 */
final class PackLanes {
    /** Records one draw with the pack's program built for it. */
    interface Recorder {
        void record(DrawCall call, PackProgram program);
    }

    private PackLanes() {
    }

    /**
     * Draws {@code calls} with the first of {@code lanes} the pack installed.
     *
     * @param view  the camera's view; null in the shadow pass, which has the light's set and marks no world drawn
     * @param begin runs once the pack's pass is open, before the first draw, and {@code end} after the last
     * @return false when the pack installed none of the lanes
     * @throws IllegalStateException when a program does not build
     */
    static boolean draw(List<Family> lanes, List<DrawCall> calls, Matrix4fc view, FlywheelEngine.Frame frame,
                        Runnable begin, Recorder recorder, Runnable end) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        Family lane = pass == null ? null
                : lanes.stream().filter(each -> pass.laneVariants(each) != null).findFirst().orElse(null);
        if (lane == null) return false;
        LaneVariants variants = pass.laneVariants(lane);
        // every program is built before the pack's pass opens: a build may not run inside one
        if (calls.isEmpty()) return true;
        List<PackProgram> programs = new ArrayList<>(calls.size());
        for (DrawCall call : calls) {
            programs.add(variants.get(PackProgram.Kind.of(call.program()),
                    builder -> PackProgram.build(builder, call.program())));
        }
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
        return true;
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
            // instances are placed against the render origin; the pack's stage expects the camera at the origin
            Vec3 camera = frame.context().camera().getPosition();
            Vec3i origin = frame.renderOrigin();
            modelView.translate((float) (origin.getX() - camera.x), (float) (origin.getY() - camera.y),
                    (float) (origin.getZ() - camera.z));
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
     * Block models, on the block atlas: what Create's renderers draw with chunk render types, which Iris draws
     * outside chunks as moving blocks (MOVING_BLOCK), through gbuffers_block even when see-through.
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
     * geometry, as Iris tests moving blocks and, in the shadow pass, solid ones.
     */
    static float alphaReference(Family lane, Material material) {
        float cutout = cutoutReference(material.cutout());
        boolean shadow = lane == Family.SHADOW_BLOCK || lane == Family.SHADOW_ENTITIES;
        if (!blockGeometry(material) || shadow && seeThrough(material)) return cutout;
        return Math.max(cutout, 0.1F);
    }

    /** For Flywheel's own cutouts; a tenth for any other. */
    private static float cutoutReference(CutoutShader cutout) {
        if (cutout == CutoutShaders.OFF) return 0;
        if (cutout == CutoutShaders.EPSILON) return 0.01F;
        if (cutout == CutoutShaders.HALF) return 0.5F;
        return 0.1F;
    }
}
