// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.enums.rendering.EDhApiHeightFogMixMode;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiFogRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;

/** Writes the block of {@code lod_frame.glsl}. */
final class LodFrameValues {
    static final int BYTES = 176;
    /** In blocks, as Distant Horizons has it. */
    private static final float EARTH = 6_371_000;
    /** Keeps the near cut's circle clear of the near plane, as Distant Horizons does. */
    private static final float CUT_MARGIN = 16;

    private LodFrameValues() {
    }

    /** What doesn't come from the fog Distant Horizons hands over. */
    record View(Matrix4f clip, float cameraHeight, float nearPlane, int blockDistance, int worldHeight) {}

    static void write(long to, View view, LodSettings settings, DhApiFogRenderParam fog) {
        view.clip.getToAddress(to);
        writeFog(to + 64, view, fog);
        long at = to + 144;
        float base = fog == null || fog.getHeightFogDirection().basedOnCamera ? 0
                : fog.getHeightFogBaseHeight() - view.cameraHeight;
        put(at, base, view.cameraHeight, globe(settings), nearCut(view.nearPlane, settings));
        put(at + 16, settings.noiseSteps().getValue(), settings.noiseStrength().getValue(),
                settings.noiseEnd().getValue(), settings.noise().getValue() ? 1 : 0);
    }

    /** The radius of the globe that the world is laid on, or 0 for a flat one. */
    static float globe(LodSettings settings) {
        int curvature = settings.curvature().getValue();
        return Math.abs(curvature) > 1 ? EARTH / curvature : 0;
    }

    /** How far from the camera the first LODs show. */
    static float nearCut(float nearPlane, LodSettings settings) {
        return nearPlane + (settings.lodsOnly().getValue() ? 0 : CUT_MARGIN);
    }

    private static void writeFog(long to, View view, DhApiFogRenderParam fog) {
        if (fog == null) {
            MemoryUtil.memSet(to, 0, 5 * 16);
            return;
        }
        put(to, fog.getFogColor().getRed() / 255F, fog.getFogColor().getGreen() / 255F,
                fog.getFogColor().getBlue() / 255F, 1);
        put(to + 16, fog.getFarFogStartPercent(), inverse(fog.getFarFogEndPercent() - fog.getFarFogStartPercent()),
                fog.getFarFogMinThickness(), fog.getFarFogMaxThickness() - fog.getFarFogMinThickness());
        put(to + 32, fog.getHeightFogStartPercent(),
                inverse(fog.getHeightFogEndPercent() - fog.getHeightFogStartPercent()),
                fog.getHeightFogMinThickness(), fog.getHeightFogMaxThickness() - fog.getHeightFogMinThickness());
        put(to + 48, fog.getFarFogDensity(), fog.getHeightFogDensity(), 1F / view.blockDistance,
                1F / view.worldHeight);
        EDhApiHeightFogMixMode mode = fog.getHeightFogMixingMode();
        MemoryUtil.memPutInt(to + 64, fog.getFarFogFalloff().value);
        MemoryUtil.memPutInt(to + 68, fog.getHeightFogFalloff().value);
        MemoryUtil.memPutInt(to + 72, mode.value);
        MemoryUtil.memPutInt(to + 76, (fog.getHeightFogDirection().fogAppliesUp ? 1 : 0)
                | (fog.getHeightFogDirection().fogAppliesDown ? 2 : 0));
    }

    private static float inverse(float length) {
        return Math.abs(length) < 1e-5F ? 1e5F : 1 / length;
    }

    private static void put(long to, float x, float y, float z, float w) {
        MemoryUtil.memPutFloat(to, x);
        MemoryUtil.memPutFloat(to + 4, y);
        MemoryUtil.memPutFloat(to + 8, z);
        MemoryUtil.memPutFloat(to + 12, w);
    }

    /**
     * The game's view with Distant Horizons' near and far planes, for reversed depth from 1 to 0. Distant Horizons
     * replaces two numbers of the game's projection instead, which is wrong while the view bobs: the game bobs in the
     * projection, and Vulkan would clip half the far LODs away with each step.
     */
    static Matrix4f clip(DhApiMat4f projection, DhApiMat4f planes, DhApiMat4f view) {
        // of an upright projection, depth is planes.m22 * z + planes.m23, and the bobbed z is minus the fourth row
        return new Matrix4f(projection.m00, projection.m10, -planes.m22 * projection.m30, projection.m30,
                projection.m01, projection.m11, -planes.m22 * projection.m31, projection.m31,
                projection.m02, projection.m12, -planes.m22 * projection.m32, projection.m32,
                projection.m03, projection.m13, -planes.m22 * projection.m33 + planes.m23, projection.m33)
                .mul(new Matrix4f(view.m00, view.m10, view.m20, view.m30, view.m01, view.m11, view.m21, view.m31,
                        view.m02, view.m12, view.m22, view.m32, view.m03, view.m13, view.m23, view.m33));
    }
}
