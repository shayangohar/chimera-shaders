// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.config.ChimeraConfig;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.shaderpack.PackRenderingPhase;
import net.vulkanmod.Initializer;
import net.vulkanmod.render.vertex.TerrainRenderType;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;

/**
 * The section layers VulkanMod draws. Its builds put solid blocks into cutout_mipped, cutout too under
 * uniqueOpaqueLayer, and tripwire into translucent (BuildTask.compactRenderTypes).
 */
public final class TerrainLayers {
    /** Reforged's shared mesh for solids and mipmapped cutouts. */
    public static final TerrainRenderType OPAQUE = TerrainRenderType.CUTOUT_MIPPED;

    private TerrainLayers() {}

    public static TerrainRenderType mesh(TerrainRenderType layer) {
        return layer == TerrainRenderType.SOLID ? OPAQUE : layer;
    }

    /** Keep the whole mesh together for shadows and when either main-view program is missing. */
    public static boolean split() {
        if (!ChimeraRenderer.packProjectionActive() || ChimeraRenderer.shadowPassActive()
                || !ChimeraTerrainPipelines.isExtendedMode() || !ChimeraConfig.get().splitSolidTerrain()) return false;
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        return !pass.session.packPostChainRejected && pass.pipelines.solidRoute != null
                && (pass.pipelines.cutoutRoute != null || pass.pipelines.terrainRoute != null);
    }

    public static GraphicsPipeline splitPipeline(TerrainRenderType type) {
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass == null) return null;
        var route = pass.pipelines.terrain(type);
        return route == null || route == pass.pipelines.terrainRoute ? null : route.pipeline();
    }

    public static boolean drawn(TerrainRenderType type) {
        if (type == TerrainRenderType.SOLID) return split();
        return (Initializer.CONFIG.uniqueOpaqueLayer
                ? TerrainRenderType.COMPACT_RENDER_TYPES : TerrainRenderType.SEMI_COMPACT_RENDER_TYPES).contains(type);
    }

    /** Iris's SodiumPrograms.getAlphaTest. */
    public static float irisAlphaReference(TerrainRenderType type) {
        return type == TerrainRenderType.CUTOUT || type == TerrainRenderType.CUTOUT_MIPPED ? 0.1F : 0.0F;
    }

    /**
     * Sodium draws its cutout passes in the solid call, so under Iris every opaque block reads TERRAIN_SOLID.
     * Some packs voxelise only that stage.
     */
    public static PackRenderingPhase phase(TerrainRenderType type) {
        return switch (type) {
            case SOLID, CUTOUT_MIPPED, CUTOUT -> PackRenderingPhase.TERRAIN_SOLID;
            case TRANSLUCENT -> PackRenderingPhase.TERRAIN_TRANSLUCENT;
            case TRIPWIRE -> PackRenderingPhase.TRIPWIRE;
        };
    }
}
