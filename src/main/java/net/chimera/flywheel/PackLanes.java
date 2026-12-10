// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.engine_room.flywheel.api.material.CutoutShader;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import java.util.ArrayList;
import java.util.List;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.LaneVariants;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.shaderpack.GeometryOutputPlan;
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
     * @param view  the camera's view, or null to keep the matrix that is set, as the shadow pass has the light's
     * @param begin runs once the pack's pass is open, before the first draw
     * @return false when the pack installed none of the lanes
     * @throws IllegalStateException when a program does not build or the pack's pass does not open
     */
    static boolean draw(List<Family> lanes, List<DrawCall> calls, Matrix4fc view, FlywheelEngine.Frame frame,
                        Runnable begin, Recorder recorder) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        Family lane = pass == null ? null
                : lanes.stream().filter(each -> pass.laneVariants(each) != null).findFirst().orElse(null);
        if (lane == null) return false;
        LaneVariants variants = pass.laneVariants(lane);
        // every program is built before the pack's pass opens: a build may not run inside one
        if (calls.isEmpty()) return true;
        List<PackProgram> programs = new ArrayList<>(calls.size());
        for (DrawCall call : calls) {
            programs.add(variants.get(call.program(), builder -> PackProgram.build(builder, call.program())));
        }
        // the lane's builds are one program, so they read the same images and write the same outputs
        pass.prepareProgramImages(programs.get(0).entity().pipeline());
        GeometryOutputPlan outputs = programs.get(0).entity().outputPlan();
        if (outputs != null && !outputs.requiresDynamicAttachments()) outputs = null;
        if (outputs != null && !pass.beginPackFamilyWindow(outputs)) {
            throw new IllegalStateException("the pack's outputs did not open for " + lane);
        }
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
            record(lane, calls, programs, recorder);
        } finally {
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
            if (outputs != null) pass.endPackFamilyWindow(outputs);
            if (view != null) pass.markWorldDrawn();
        }
        return true;
    }

    private static void record(Family lane, List<DrawCall> calls, List<PackProgram> programs, Recorder recorder) {
        for (int i = 0; i < calls.size(); i++) {
            GraphicsPipeline pipeline = programs.get(i).entity().pipeline();
            // the pack's uniforms for this draw are those of the lane's own models
            if (!ChimeraEntityBridge.beginDraw(lane, pipeline, alphaReference(calls.get(i).material().cutout()))) {
                throw new IllegalStateException("the pack's " + lane + " lane is not drawing");
            }
            try {
                recorder.record(calls.get(i), programs.get(i));
            } finally {
                ChimeraEntityBridge.endDraw();
            }
        }
    }

    /** The alpha a pack's fragment stage discards below, for Flywheel's own cutouts; a tenth for any other. */
    static float alphaReference(CutoutShader cutout) {
        if (cutout == CutoutShaders.OFF) return 0;
        if (cutout == CutoutShaders.EPSILON) return 0.01F;
        if (cutout == CutoutShaders.HALF) return 0.5F;
        return 0.1F;
    }
}
