// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

import java.util.List;

/**
 * Draws what a mod batches in a buffer source of its own with the pack's programs, such as Create's outlines and
 * schematics. As in Iris, the vertices widen when the batch starts and the program is picked when it draws.
 */
public final class PackBatches {
    private PackBatches() {}

    /** The format a batch of {@code type} starts in: the pack's if it would draw the batch now, else its own. */
    public static VertexFormat format(MultiBufferSource.BufferSource source, RenderType type) {
        VertexFormat host = type.format();
        if (!RenderSystem.isOnRenderThread() || !ChimeraEntityBridge.routesWorldBuffers()
                || FamilyBufferSource.routes(source)) {
            return host;
        }
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        // Iris replaces shaders only while the main image is bound
        if (pass == null || !pass.drawsToWorld()) return host;
        Family family = ChimeraEntityBridge.ownSourceFamily(type);
        return family == null ? host : ChimeraEntityBridge.widenedFormat(family, host);
    }

    /** Draws or drops a batch that {@link #format} widened; false leaves any other to the host. */
    public static boolean draw(RenderType type, MeshData mesh) {
        VertexFormat format = mesh.drawState().format();
        if (format == type.format() || !ChimeraVertexFormats.isFamilyFormat(format)) return false;
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        Family family = pass == null ? null : ChimeraEntityBridge.ownSourceFamily(type);
        if (family == null || ChimeraEntityBridge.widenedFormat(family, type.format()) != format) {
            // the host has no program for these vertices
            ChimeraEntityBridge.noteBatchDropped(type);
            mesh.close();
            return true;
        }
        FamilyRenderType drawn = new FamilyRenderType(family, ChimeraEntityBridge.ownSourcePhase(family), type);
        pass.drawFamilyBatches(List.of(drawn), batch -> batch.draw(mesh), batch -> mesh.close());
        return true;
    }
}
