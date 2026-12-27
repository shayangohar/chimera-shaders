// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.mojang.blaze3d.systems.RenderSystem;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.ChimeraTextures;
import net.chimera.render.GpuTimer;
import net.chimera.render.GrownBuffer;
import net.chimera.render.PackLods;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.shader.ExpectedDraws;
import net.chimera.shaderpack.LodPipelines;
import net.minecraft.client.renderer.RenderType;
import net.vulkanmod.render.chunk.TerrainRenderState;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import org.lwjgl.opengl.GL11;

/**
 * Draws LODs with a shader pack's dh_* programs, in the windows {@link PackLods} opens. Packs get forward depth and
 * matrices of their own for them, so nothing of {@link LodFrameValues} applies.
 */
final class ShadedLods {
    private static final int[] HOST_TEXTURES = {0, 2};

    /** For each frame under way the opaque pass's and then the water's. */
    private final List<GrownBuffer> origins = new ArrayList<>();

    /** Draws what one pass gathered: opaque LODs and boxes, or water. A failure costs the pack its LODs alone. */
    void draw(LodFrame frame, GrownBuffer models) {
        PackLods lods = ChimeraRenderer.getMainPass().lods();
        boolean water = frame.water.count() > 0;
        String part = water ? "water" : "opaque";
        GpuTimer.push("distant horizons", part);
        try {
            GrownBuffer places = places(frame, water);
            if (water) {
                lods.drawWater(program -> record(program, true, Family.WATER, false, models, places,
                        frame.water::farToNear));
                return;
            }
            PackLods.Draws solids = program -> record(program, false, Family.TERRAIN, false, models, places,
                    frame.solid::byPage);
            PackLods.Draws boxes = program -> record(program, false, Family.TERRAIN, true, models, places,
                    frame.boxes::byPage);
            lods.drawOpaque(frame.solid.count() == 0 ? null : solids, frame.boxes.count() == 0 ? null : boxes);
        } catch (RuntimeException | LinkageError failure) {
            lods.fail(failure);
        } finally {
            GpuTimer.pop("distant horizons", part);
        }
    }

    /** Draws what the frame's opaque pass gathered to cast shadows, in the shadow map's window. */
    void cast(GraphicsPipeline pipeline, LodFrame frame, GrownBuffer models, boolean water) {
        LodDraws casters = water ? frame.waterCasters : frame.casters;
        record(pipeline, water, Family.SHADOW_TERRAIN, false, models, places(frame, false),
                water ? casters::farToNear : casters::byPage);
    }

    private GrownBuffer places(LodFrame frame, boolean water) {
        int index = 2 * Renderer.getCurrentFrame() + (water ? 1 : 0);
        while (origins.size() <= index) origins.add(new GrownBuffer(false));
        GrownBuffer places = origins.get(index);
        places.ensure(frame.originBytes());
        frame.writeOrigins(places.address());
        return places;
    }

    private static void record(GraphicsPipeline pipeline, boolean water, Family family, boolean boxes,
                               GrownBuffer models, GrownBuffer places, Consumer<LodDraws.Sink> draws) {
        RenderType type = water ? RenderType.translucent() : RenderType.solid();
        TerrainRenderState.prepareWorldTerrainState();
        type.setupRenderState();
        VRenderSystem.setPrimitiveTopologyGL(GL11.GL_TRIANGLES);
        // Iris's for boxes; water stays culled, as Distant Horizons undoes Iris's own choice there
        VRenderSystem.depthFunc(boxes ? GL11.GL_LEQUAL : GL11.GL_LESS);
        boolean open = ChimeraEntityBridge.beginDraw(family, pipeline, 0);
        try {
            // the first frames go without while the driver makes the pipeline
            if (!open || !ExpectedDraws.ready(pipeline)) return;
            for (int unit : HOST_TEXTURES) {
                VTextureSelector.bindTexture(unit, ChimeraTextures.imageOrWhite(RenderSystem.getShaderTexture(unit)));
            }
            draws.accept(new LodSink(pipeline, LodPipelines.buffers(pipeline), models, places,
                    boxes ? LodFrame.QUADS_PER_BOX : 1));
        } finally {
            if (open) ChimeraEntityBridge.endDraw();
            type.clearRenderState();
        }
    }
}
