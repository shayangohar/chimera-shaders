// SPDX-License-Identifier: LGPL-3.0-only
// The depth of one layer of see-through parts (DepthLayers): what lies past the nearer layer and no farther than the
// world or translucent terrain's surface, where the material's own shaders keep the pixel. A pack can draw reflections
// on a clear pixel, such as a window's, so those count too, but only nearer than a bound of their own.

#include "chimera:internal/light.glsl"

// two steps of a 24-bit depth buffer; closer than that, two parts are one layer
const float _CHIMERA_LAYER_STEP = 1.2e-7;

// a texture of one texel stands for no bound
float _chimera_bound(sampler2D depths, float none) {
    return textureSize(depths, 0).x > 1 ? texelFetch(depths, ivec2(gl_FragCoord.xy), 0).r : none;
}

void main() {
    _flw_unpackMaterialProperties(uint(_chimera_draw.x), flw_material);
    flw_sampleColor = texture(flw_diffuseTex, flw_vertexTexCoord);
    flw_fragColor = flw_sampleColor * flw_vertexColor;
    flw_fragOverlay = flw_vertexOverlay;
    flw_fragLight = flw_vertexLight;
    flw_materialFragment();
    float depth = gl_FragCoord.z;
    if (depth <= _chimera_bound(_chimera_nearer, -1.0) + _CHIMERA_LAYER_STEP
            || depth > _chimera_bound(_chimera_world, 1.0) || depth > _chimera_bound(_chimera_surface, 1.0)
            || flw_fragColor.a <= 0.0 && depth + _CHIMERA_LAYER_STEP >= _chimera_bound(_chimera_clear, 2.0)) {
        discard;
    }
    #ifdef _FLW_USE_DISCARD
    if (flw_discardPredicate(flw_fragColor)) discard;
    #endif
}
