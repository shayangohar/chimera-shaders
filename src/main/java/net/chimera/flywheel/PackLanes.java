// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.engine_room.flywheel.api.material.CutoutShader;
import dev.engine_room.flywheel.api.material.DepthTest;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import dev.engine_room.flywheel.api.material.WriteMask;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import net.chimera.flywheel.vanilla.DrawnPrograms;
import net.chimera.flywheel.vanilla.GameModelMaterial;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.DepthLayers;
import net.chimera.render.LaneVariants;
import net.chimera.render.LoadWait;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.shaderpack.GeometryOutputPlan;
import net.chimera.shaderpack.PackPipelines;
import net.minecraft.world.inventory.InventoryMenu;
import org.joml.Matrix4fStack;
import org.joml.Matrix4fc;

/**
 * Draws instances inside a shader pack's passes with the pack's own programs, each built around Flywheel's vertex
 * stage for the kind of instance it draws ({@link PackProgram}).
 */
final class PackLanes {
    interface Recorder {
        /** Has the draw's pipeline created on a worker, if it has none. */
        void expect(DrawCall call, PackProgram program, boolean atDepth);

        /**
         * False, drawing nothing, while its pipeline is still being created.
         *
         * @param atDepth whether to draw only where the depth is already the draw's (DepthLayers)
         */
        boolean record(DrawCall call, PackProgram program, boolean atDepth);
    }

    /** A draw and its program on a lane, with the one for its depth alone when it draws in depth order. */
    private record Chosen(DrawCall call, PackProgram program, PackProgram depth) {
    }

    private PackLanes() {
    }

    /**
     * Draws each of {@code calls} with the first of {@code lanes} the pack installed whose program builds for its
     * kind of instance; a kind whose program does not build takes the next lane. While a program still compiles, its
     * draws wait only as {@link LoadWait} lets them and are otherwise left out: another lane's program would take as
     * long. Nothing draws when the pack installed none of the lanes.
     *
     * @param view  the camera's view; null in the shadow pass, which has the light's set and marks no world drawn
     * @param begin runs once the pack's pass is open, before the first draw, and {@code end} after the last
     * @throws IllegalStateException when a kind's program builds in none of them
     */
    static void draw(List<Family> lanes, List<DrawCall> calls, Matrix4fc view, Runnable begin, Recorder recorder,
                     Runnable end) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass == null) return;
        RuntimeException failed = null;
        List<DrawCall> left = calls;
        for (Family lane : lanes) {
            LaneVariants variants = pass.laneVariants(lane);
            if (variants == null) continue;
            // every program is created before the pack's pass opens: that may not happen inside one
            List<Chosen> drawn = new ArrayList<>();
            List<DrawCall> rest = new ArrayList<>();
            if (LoadWait.GAME.left() > 0) start(variants, lane, left);
            for (DrawCall call : left) {
                try {
                    Chosen chosen = choose(variants, lane, call);
                    if (chosen != null) drawn.add(chosen);
                    else DrawnPrograms.note(call.material(), false);
                } catch (RuntimeException failure) {
                    failed = failure;
                    rest.add(call);
                }
            }
            if (!drawn.isEmpty() && !pass.inputsReady(lane, drawn.get(0).program().built().pipeline())) {
                drawn.forEach(chosen -> rest.add(chosen.call()));
            } else if (!drawn.isEmpty()) {
                draw(pass, lane, drawn, view, begin, recorder, end);
            }
            left = rest;
            if (left.isEmpty()) return;
        }
        if (failed != null) {
            throw new IllegalStateException("no lane's program builds for " + left.size() + " draws", failed);
        }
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
            PackProgram.start(variants, lane, call.program(), false);
            if (variants.layers() && layered(lane, call.material())) {
                PackProgram.start(variants, lane, call.program(), true);
            }
        }
    }

    /** What draws {@code call} on {@code lane}, or null while it compiles. */
    private static Chosen choose(LaneVariants variants, Family lane, DrawCall call) {
        PackProgram depth = null;
        boolean layered = variants.layers() && layered(lane, call.material());
        if (layered) {
            try {
                depth = PackProgram.get(variants, lane, call.program(), true);
            } catch (RuntimeException unbuilt) {
                // LaneVariants logged why; the draw keeps the order it is listed in
                layered = false;
            }
        }
        PackProgram program = PackProgram.get(variants, lane, call.program(), false);
        return program == null || layered && depth == null ? null : new Chosen(call, program, depth);
    }

    /**
     * Whether a draw on {@code lane} blends in depth order, if the pack asks for that ({@link LaneVariants#layers}):
     * its material leaves the order to the backend.
     */
    static boolean layered(Family lane, Material material) {
        return lane == Family.COLORWHEEL_TRANSLUCENT && material.transparency() == Transparency.ORDER_INDEPENDENT
                && material.depthTest() == DepthTest.LEQUAL && material.writeMask() == WriteMask.COLOR_DEPTH;
    }

    /** Whether the pack runs its Colorwheel programs. */
    static boolean colorwheel() {
        return installed(Family.COLORWHEEL);
    }

    static boolean installed(Family lane) {
        return variants(lane) != null;
    }

    private static LaneVariants variants(Family lane) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        return pass == null ? null : pass.laneVariants(lane);
    }

    /** Has a worker compile {@code key}'s program on a lane the pack installed. */
    static void start(Family lane, ProgramKey key) {
        PackProgram.start(variants(lane), lane, key, false);
    }

    /** {@code key}'s program on a lane the pack installed, as PackProgram gets it. */
    static PackProgram program(Family lane, ProgramKey key) {
        return PackProgram.get(variants(lane), lane, key, false);
    }

    /** Runs {@code body} where {@code program} draws, as {@link #draw} would; false when its window cannot open. */
    static boolean inLane(PackProgram program, Matrix4fc view, Runnable begin, Runnable body, Runnable end) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        return inWindow(pass, program, () -> placed(pass, view, begin, body, end));
    }

    /** The lanes whose programs read terrain vertices and the camera's own view. */
    static boolean terrain(Family lane) {
        return lane == Family.TERRAIN || lane == Family.WATER || lane == Family.SHADOW_TERRAIN
                || lane.colorwheel() != null;
    }

    /** The lane of the Colorwheel program a material asks for, in the level or the shadow pass, as Colorwheel picks. */
    static Family colorwheelLane(Material material, boolean shadow) {
        return switch (material.transparency()) {
            case OPAQUE, CRUMBLING -> shadow ? Family.COLORWHEEL_SHADOW : Family.COLORWHEEL;
            case ADDITIVE -> shadow ? Family.COLORWHEEL_SHADOW_ADDITIVE : Family.COLORWHEEL_ADDITIVE;
            case LIGHTNING -> shadow ? Family.COLORWHEEL_SHADOW_LIGHTNING : Family.COLORWHEEL_LIGHTNING;
            case GLINT -> shadow ? Family.COLORWHEEL_SHADOW_GLINT : Family.COLORWHEEL_GLINT;
            case TRANSLUCENT, ORDER_INDEPENDENT -> shadow ? Family.COLORWHEEL_SHADOW_TRANSLUCENT
                    : Family.COLORWHEEL_TRANSLUCENT;
        };
    }

    private static void draw(ChimeraMainPass pass, Family lane, List<Chosen> draws, Matrix4fc view, Runnable begin,
                             Recorder recorder, Runnable end) {
        DepthLayers layers = pass.depthLayers();
        List<Chosen> listed = draws.stream().filter(draw -> draw.depth() == null).toList();
        List<Chosen> layered = draws.stream().filter(draw -> draw.depth() != null).toList();
        Consumer<Runnable> placed = body -> placed(pass, view, begin, body, end);
        // what has an order of its own comes first, as Flywheel draws it before order-independent parts
        if (!listed.isEmpty()) {
            inWindow(pass, listed.get(0).program(), () -> placed.accept(() ->
                    record(lane, listed, Chosen::program, recorder, false)));
        }
        if (!layered.isEmpty()) {
            Runnable depths = () -> record(lane, layered, Chosen::depth, recorder, false);
            pass.prepareProgramImages(layered.get(0).depth().built().pipeline());
            placed.accept(() -> layers.find(depths));
            Set<Chosen> drawn = new LinkedHashSet<>();
            inWindow(pass, layered.get(0).program(), () -> placed.accept(() ->
                    layers.draw(() -> drawn.addAll(record(lane, layered, Chosen::program, recorder, true)))));
            if (!drawn.isEmpty()) {
                placed.accept(() -> layers.settle(() -> record(lane, drawn, Chosen::depth, recorder, false)));
            }
        }
        if (view != null) pass.markWorldDrawn();
    }

    /**
     * Runs {@code body} in the pack's window for the lane, or not at all when the frame's targets are not ready, as
     * the lane's own batches draw none then. Any of the lane's builds will do as {@code program}: they are one program,
     * so they read the same images and write the same outputs.
     */
    private static boolean inWindow(ChimeraMainPass pass, PackProgram program, Runnable body) {
        PackPipelines.RoutedPipeline built = program.built();
        GeometryOutputPlan outputs = built.outputPlan();
        return pass.drawInFamilyWindow(() -> pass.prepareProgramImages(built.pipeline()),
                outputs != null && outputs.requiresDynamicAttachments() ? outputs : null, body);
    }

    /** Runs {@code body}, the draws themselves, with the pack's pass open and the lane's view set. */
    private static void placed(ChimeraMainPass pass, Matrix4fc view, Runnable begin, Runnable body, Runnable end) {
        Matrix4fStack modelView = RenderSystem.getModelViewStack();
        modelView.pushMatrix();
        try {
            pass.rebindMainTarget();
            if (view != null) modelView.set(view);
            RenderSystem.applyModelViewMatrix();
            begin.run();
            try {
                body.run();
            } finally {
                end.run();
            }
        } finally {
            modelView.popMatrix();
            RenderSystem.applyModelViewMatrix();
        }
    }

    /** @return those that drew */
    private static List<Chosen> record(Family lane, Collection<Chosen> draws, Function<Chosen, PackProgram> programs,
                                       Recorder recorder, boolean atDepth) {
        if (LoadWait.GAME.left() > 0) {
            // all first, so they are created side by side while the draws wait
            draws.forEach(draw -> recorder.expect(draw.call(), programs.apply(draw), atDepth));
        }
        List<Chosen> drawn = new ArrayList<>();
        for (Chosen draw : draws) {
            PackProgram program = programs.apply(draw);
            // the pack's uniforms for this draw are those of the lane's own models
            if (!ChimeraEntityBridge.beginDraw(lane, program.built().pipeline(),
                    alphaReference(lane, draw.call().material()))) {
                throw new IllegalStateException("the pack's " + lane + " lane is not drawing");
            }
            try {
                if (recorder.record(draw.call(), program, atDepth)) drawn.add(draw);
            } finally {
                ChimeraEntityBridge.endDraw();
            }
        }
        return drawn;
    }

    /**
     * Block models, on the block atlas: what Create's renderers draw with chunk render types, and Iris, outside
     * chunks, draws as moving blocks.
     */
    static boolean blockGeometry(Material material) {
        return material.texture().equals(InventoryMenu.BLOCK_ATLAS) && !gameModel(material);
    }

    /** A model of the game's own, which Iris draws with its owner's program and Colorwheel never sees. */
    static boolean gameModel(Material material) {
        return material instanceof GameModelMaterial;
    }

    /** The program for what is not block geometry: the block-entity one for all but some of the game's own models. */
    static GameModelMaterial.Program program(Material material) {
        return material instanceof GameModelMaterial game ? game.program() : GameModelMaterial.Program.BLOCK_ENTITY;
    }

    /**
     * Translucent blending, which draws after translucent terrain and casts after the pre-translucent copy. A game
     * model blends only as its renderer does, with no pixel to see through ({@link GameModelMaterial.Program}).
     */
    static boolean seeThrough(Material material) {
        return !gameModel(material) && (material.transparency() == Transparency.TRANSLUCENT
                || material.transparency() == Transparency.ORDER_INDEPENDENT);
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

    /** For Flywheel's own cutouts; a tenth for a mod's, whose predicate runs only in a Colorwheel lane. */
    private static float cutoutReference(CutoutShader cutout) {
        if (cutout == CutoutShaders.OFF) return 0;
        if (cutout == CutoutShaders.EPSILON) return 0.01F;
        if (cutout == CutoutShaders.HALF) return 0.5F;
        return 0.1F;
    }
}
