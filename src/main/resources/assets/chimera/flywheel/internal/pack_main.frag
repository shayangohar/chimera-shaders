// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Colorwheel's clrwl_computeFragment, which runs the material's fragment, light and cutout shaders per pixel. The face
// shading is adapted from Flywheel's internal/common.frag, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

#include "chimera:internal/light.glsl"
#include "chimera:internal/diffuse.glsl"

#ifdef _CHIMERA_OLD_LIGHTING
float _chimera_diffuseFactor() {
    if (flw_material.cardinalLightingMode == 2u) return _chimera_diffuseFromLightDirections(flw_vertexNormal);
    if (flw_material.cardinalLightingMode != 1u) return 1.0;
    return flw_constantAmbientLight == 1u ? _chimera_diffuseNether(flw_vertexNormal)
            : _chimera_diffuse(flw_vertexNormal);
}
#endif

vec4 clrwl_overlayColor = vec4(0.0);

void clrwl_materialFragment() {
    flw_materialFragment();
    if (flw_material.useOverlay) {
        vec4 texel = chimeraOverlayAt(flw_fragOverlay);
        clrwl_overlayColor = vec4(texel.rgb, 1.0 - texel.a);
    }
}

void clrwl_shaderLight() {
    // pack_terrain_main.vert has lit a narrow face at its corners
    if (_chimera_vertexLight.z < 0.0) flw_shaderLight();
    else flw_fragColor.rgb *= _chimera_vertexLight.z;
    #ifdef _CHIMERA_OLD_LIGHTING
    // Minecraft shades the faces for such a pack, so a part's are shaded here
    flw_fragColor.rgb *= _chimera_diffuseFactor();
    #endif
}

void clrwl_computeDiscard(vec4 color) {
    #ifdef _FLW_USE_DISCARD
    if (flw_discardPredicate(color)) discard;
    #endif
}

void clrwl_computeFragment(vec4 sampleColor, out vec4 fragColor, out vec2 fragLight, out float ao,
                           out vec4 overlayColor) {
    flw_sampleColor = sampleColor;
    flw_fragColor = sampleColor * flw_vertexColor;
    flw_fragOverlay = flw_vertexOverlay;
    flw_fragLight = flw_vertexLight;
    clrwl_materialFragment();
    vec3 unlit = flw_fragColor.rgb;
    clrwl_shaderLight();
    // the light shader's darkening is the occlusion: the most of any channel it kept
    vec3 kept = flw_fragColor.rgb / max(unlit, vec3(1e-6));
    ao = flw_material.ambientOcclusion ? clamp(max(max(kept.r, kept.g), kept.b), 0.0, 1.0) : 1.0;
    clrwl_computeDiscard(flw_fragColor);
    fragColor = flw_fragColor;
    // the middle of the light level's lightmap texel
    fragLight = flw_fragLight + 1.0 / 32.0;
    overlayColor = clrwl_overlayColor;
}

void main() {
    _flw_unpackMaterialProperties(uint(_chimera_draw.x), flw_material);
    flw_vertexLight = _chimera_vertexLight.xy;
    // the fog distance, spherical or cylindrical as the fog's shape is
    vec3 offset = flw_vertexPos.xyz - flw_cameraPos;
    flw_distance = flw_fogShape == 0 ? length(offset) : max(length(offset.xz), abs(offset.y));
    chimeraPackMain();
}
