// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigValue;
import com.seibel.distanthorizons.api.interfaces.config.client.IDhApiGraphicsConfig;
import com.seibel.distanthorizons.api.interfaces.config.client.IDhApiNoiseTextureConfig;

/** The settings of Distant Horizons that its engines follow; each reads the live value. */
record LodSettings(IDhApiConfigValue<Boolean> rendering, IDhApiConfigValue<Integer> chunkDistance,
                   IDhApiConfigValue<Boolean> boxes, IDhApiConfigValue<Boolean> clouds,
                   IDhApiConfigValue<Integer> curvature, IDhApiConfigValue<Boolean> lodsOnly,
                   IDhApiConfigValue<Boolean> noise, IDhApiConfigValue<Integer> noiseSteps,
                   IDhApiConfigValue<Float> noiseStrength, IDhApiConfigValue<Integer> noiseEnd) {
    /** Once Distant Horizons has started. */
    static LodSettings read() {
        IDhApiGraphicsConfig graphics = DhApi.Delayed.configs.graphics();
        IDhApiNoiseTextureConfig noise = graphics.noiseTexture();
        return new LodSettings(graphics.renderingEnabled(), graphics.chunkRenderDistance(),
                graphics.genericRendering().renderingEnabled(), graphics.genericRendering().cloudRenderingEnabled(),
                graphics.earthCurvatureRatio(), graphics.lodOnlyMode(), noise.noiseEnabled(), noise.noiseSteps(),
                noise.noiseIntensity(), noise.noiseDropoff());
    }
}
