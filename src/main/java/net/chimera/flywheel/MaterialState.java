// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's MaterialRenderState, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

package net.chimera.flywheel;

import com.mojang.blaze3d.platform.GlStateManager.DestFactor;
import com.mojang.blaze3d.platform.GlStateManager.SourceFactor;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import dev.engine_room.flywheel.api.material.DepthTest;
import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.material.Transparency;
import net.vulkanmod.vulkan.VRenderSystem;
import org.lwjgl.opengl.GL11;

/**
 * A material's fixed-function state, set through the game's render state, which VulkanMod turns into the pipeline
 * variant and dynamic state of the next draw.
 */
final class MaterialState {
    private MaterialState() {
    }

    /** Before the first draw, as whatever drew last may have left strips or lines behind. */
    static void triangles() {
        VRenderSystem.setPrimitiveTopology(VertexFormat.Mode.TRIANGLES);
        VRenderSystem.setPolygonModeGL(GL11.GL_FILL);
    }

    static void apply(Material material) {
        if (material.backfaceCulling()) RenderSystem.enableCull();
        else RenderSystem.disableCull();
        polygonOffset(material.polygonOffset());
        depthTest(material.depthTest());
        blend(material.transparency());
        RenderSystem.depthMask(material.writeMask().depth());
        boolean colour = material.writeMask().color();
        RenderSystem.colorMask(colour, colour, colour, colour);
    }

    /** The state the game expects after a batch of its own draws. */
    static void reset() {
        RenderSystem.enableCull();
        polygonOffset(false);
        RenderSystem.disableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.disableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.depthMask(true);
        RenderSystem.colorMask(true, true, true, true);
    }

    private static void polygonOffset(boolean on) {
        if (on) {
            RenderSystem.polygonOffset(-1.0F, -10.0F);
            RenderSystem.enablePolygonOffset();
        } else {
            RenderSystem.polygonOffset(0.0F, 0.0F);
            RenderSystem.disablePolygonOffset();
        }
    }

    private static void depthTest(DepthTest test) {
        if (test == DepthTest.OFF) {
            RenderSystem.disableDepthTest();
            return;
        }
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(switch (test) {
            case NEVER -> GL11.GL_NEVER;
            case LESS -> GL11.GL_LESS;
            case EQUAL -> GL11.GL_EQUAL;
            case GREATER -> GL11.GL_GREATER;
            case NOTEQUAL -> GL11.GL_NOTEQUAL;
            case GEQUAL -> GL11.GL_GEQUAL;
            case ALWAYS -> GL11.GL_ALWAYS;
            default -> GL11.GL_LEQUAL;
        });
    }

    private static void blend(Transparency transparency) {
        if (transparency == Transparency.OPAQUE) {
            RenderSystem.disableBlend();
            // VulkanMod makes a pipeline for each set of factors, even unused ones
            RenderSystem.defaultBlendFunc();
            return;
        }
        RenderSystem.enableBlend();
        switch (transparency) {
            case ADDITIVE -> RenderSystem.blendFunc(SourceFactor.ONE, DestFactor.ONE);
            case LIGHTNING -> RenderSystem.blendFunc(SourceFactor.SRC_ALPHA, DestFactor.ONE);
            case GLINT -> RenderSystem.blendFuncSeparate(SourceFactor.SRC_COLOR, DestFactor.ONE, SourceFactor.ZERO,
                    DestFactor.ONE);
            case CRUMBLING -> RenderSystem.blendFuncSeparate(SourceFactor.DST_COLOR, DestFactor.SRC_COLOR,
                    SourceFactor.ONE, DestFactor.ZERO);
            // an order-independent material blends as a translucent one, in depth order (DepthLayers)
            default -> RenderSystem.blendFuncSeparate(SourceFactor.SRC_ALPHA, DestFactor.ONE_MINUS_SRC_ALPHA,
                    SourceFactor.ONE, DestFactor.ONE_MINUS_SRC_ALPHA);
        }
    }
}
