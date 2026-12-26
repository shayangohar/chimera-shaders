// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.vertex.MeshData;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

import java.util.List;

/**
 * Gives a pack program to the batches a mod writes to a buffer source of its own, such as Create's outlines. Iris
 * serves them too, since it replaces the shader and widens the vertices wherever they are used. Such a source still
 * draws a batch the moment it ends it.
 */
public final class PackBatches {
    private PackBatches() {}

    /** The pack's type for a batch of {@code type} started now, or null to leave it to the host. */
    public static FamilyRenderType start(MultiBufferSource.BufferSource source, RenderType type) {
        // it hands its host only what no family draws
        if (source instanceof FamilyBufferSource || !ChimeraEntityBridge.routesWorldBuffers()) return null;
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        // Iris replaces shaders only while the main image is bound
        if (pass == null || !pass.drawsToWorld()) return null;
        Family family = ChimeraEntityBridge.familyFor(type);
        return family == null ? null : new FamilyRenderType(family, ChimeraEntityBridge.writePhase(family), type);
    }

    /** Draws a batch {@link #start} widened, in its pack window. */
    public static void draw(FamilyRenderType type, MeshData mesh) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass == null || !ChimeraEntityBridge.renderingLevel()) {
            // the pack went away under it, and the host has no program for these vertices
            mesh.close();
            return;
        }
        pass.drawFamilyBatches(List.of(type), batch -> batch.draw(mesh), batch -> mesh.close());
    }
}
