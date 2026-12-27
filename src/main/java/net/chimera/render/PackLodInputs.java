// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.shaderpack.PackEngineDefines;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;

/**
 * What the engine that draws Distant Horizons' LODs hands a pack each frame, by {@link #set} before the frame's
 * uniforms are captured (PackUniformProvider.beginFrame). The images are read when a program samples them, so they
 * have to be in the shader-read layout then; Iris's sample nearest and clamp.
 *
 * @param nearPlane Distant Horizons' near plane, in blocks
 * @param farPlane its far plane, in blocks
 * @param renderDistance its render distance, in blocks
 * @param depth dhDepthTex and dhDepthTex0, every LOD drawn so far, near 0 and far 1; null before there is one
 * @param opaqueDepth dhDepthTex1, the LODs without water; null likewise
 */
public record PackLodInputs(float nearPlane, float farPlane, int renderDistance, VulkanImage depth,
                       VulkanImage opaqueDepth) {
    private static volatile PackLodInputs current;

    /** The frame packs read from now on; null once no LODs are drawn. */
    public static void set(PackLodInputs frame) {
        current = frame;
    }

    /** This frame's, or null while the loaded pack does not see Distant Horizons. */
    public static PackLodInputs current() {
        return PackEngineDefines.distantHorizons() ? current : null;
    }

    /** Iris's DHCompat.getRenderDistance: in blocks while LODs are drawn, else the game's {@code chunks}. */
    public static int renderDistance(int chunks) {
        PackLodInputs frame = current();
        return frame == null ? chunks : frame.renderDistance;
    }

    /** The image behind {@code resource}, dhDepthTex or dhDepthTex1; white, the far plane, while there is none. */
    static VulkanImage depth(String resource) {
        PackLodInputs frame = current();
        VulkanImage image = frame == null ? null
                : resource.equals("dhDepthTex1") ? frame.opaqueDepth : frame.depth;
        return image == null ? VTextureSelector.getWhiteTexture() : image;
    }
}
