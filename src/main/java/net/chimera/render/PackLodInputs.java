// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.PackEngineDefines;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;

/**
 * What packs read of Distant Horizons beside its quads. Its distances count on every frame of a pack that sees it,
 * LODs drawn or not, so they are asked for; its depths are handed over once there are any.
 */
public final class PackLodInputs {
    /** Distant Horizons' distances in blocks, asked for at the head of each frame, before it prepares its own pass. */
    public interface Distances {
        float nearPlane();

        int renderDistance();
    }

    private static volatile boolean followed;
    private static volatile Distances distances;
    private static volatile VulkanImage depth;
    private static volatile VulkanImage opaqueDepth;

    private PackLodInputs() {}

    /** Distant Horizons draws from now on: the loaded pack loads again to see it (PackReload). */
    public static void follow(Distances source) {
        distances = source;
        followed = true;
    }

    /** It draws no more; a pack that still sees it keeps its distances until it has loaded again. */
    public static void leave() {
        followed = false;
    }

    /** Whether a pack loaded now would see Distant Horizons. */
    public static boolean followed() {
        return followed;
    }

    /**
     * The LODs' depth images from now on, near 0 and far 1, or null for none, such as before they are freed. Programs
     * sample them, nearest and clamped, so they have to be in the shader-read layout then.
     *
     * @param all dhDepthTex and dhDepthTex0, every LOD drawn so far
     * @param opaque dhDepthTex1, the LODs without water
     */
    public static void setDepths(VulkanImage all, VulkanImage opaque) {
        depth = all;
        opaqueDepth = opaque;
    }

    /** Null while the loaded pack does not see Distant Horizons. */
    public static Distances distances() {
        return PackEngineDefines.distantHorizons() ? distances : null;
    }

    /** Iris's DHCompat.getRenderDistance: in blocks for a pack that sees Distant Horizons, else {@code chunks}. */
    public static int renderDistance(int chunks) {
        Distances source = distances();
        return source == null ? chunks : source.renderDistance();
    }

    /** The far plane Iris works out itself (DHCompatInternal.getFarPlane); Distant Horizons' own lies farther out. */
    public static float farPlane(int renderDistance) {
        return (float) ((renderDistance + 512) * Math.sqrt(2.0));
    }

    /** The image behind {@code resource}, dhDepthTex or dhDepthTex1; white, the far plane, while there is none. */
    static VulkanImage depth(String resource) {
        VulkanImage image = resource.equals("dhDepthTex1") ? opaqueDepth : depth;
        return image == null ? VTextureSelector.getWhiteTexture() : image;
    }
}
