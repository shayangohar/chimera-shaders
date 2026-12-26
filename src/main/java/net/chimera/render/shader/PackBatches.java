// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.chimera.ChimeraMod;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.vertex.ChimeraVertexFormats;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;

import java.util.ArrayList;
import java.util.List;

/**
 * Draws what a mod batches in a buffer source of its own with the pack's programs, such as Create's outlines and
 * schematics. As in Iris, the vertices widen when the batch starts and the program is picked when it draws. Batches
 * drawn ahead of the deferred passes ({@link #beginEarly}) wait when they have to blend over the lit world.
 */
public final class PackBatches {
    private record Held(RenderType type, MeshData mesh) {}

    private static final List<Held> held = new ArrayList<>();
    private static boolean early;
    private static boolean logged;

    private PackBatches() {}

    /** Opens the drawing of a mod that would come after the particles, ahead of the deferred passes. */
    public static void beginEarly() {
        early = true;
        if (logged) return;
        logged = true;
        ChimeraMod.LOGGER.debug("[chimera] Create's own drawing comes before the deferred passes");
    }

    public static void endEarly() {
        early = false;
    }

    /** Whether a see-through batch that starts now will wait, so its program's inputs may still be missing. */
    public static boolean drawingEarly() {
        return early;
    }

    /** Draws what waited, in order, once translucent terrain and the particles have drawn. */
    public static void drawHeld() {
        List<Held> waiting = List.copyOf(held);
        held.clear();
        for (Held batch : waiting) {
            if (!drawNow(batch.type, batch.mesh)) batch.type.draw(batch.mesh);
        }
    }

    /** Frees what a frame left waiting, when the pack stopped drawing in the middle of it. */
    static void dropHeld() {
        early = false;
        held.forEach(batch -> batch.mesh.close());
        held.clear();
    }

    /**
     * Whether a batch drawn early waits, to blend over the lit world: see-through blocks always do, and the rest where
     * the pack blends entities. A pack that does not makes them solid, and has to light them with the solid ones.
     */
    static boolean waits(boolean seeThroughBlocks, IrisTransparency kind, boolean packBlendsEntities) {
        return seeThroughBlocks || packBlendsEntities && !kind.drawsBeforeDeferred();
    }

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

    /** Whether it drew, held or dropped a batch {@code source} ended; if not, the host draws it. */
    public static boolean draw(MultiBufferSource.BufferSource source, RenderType type, MeshData mesh) {
        if (early && !FamilyBufferSource.routes(source) && waits(ChimeraEntityBridge.seeThroughBlocks(type),
                IrisTransparency.of(type), !ChimeraRenderer.packFillsSeeThroughEntities())) {
            held.add(new Held(type, mesh));
            return true;
        }
        return drawNow(type, mesh);
    }

    /** Draws or drops a batch that {@link #format} widened; false for any other. */
    private static boolean drawNow(RenderType type, MeshData mesh) {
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
