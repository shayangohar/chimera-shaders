// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/common.vert, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE. Drawing block
// geometry with a pack's terrain and water programs follows Colorwheel's fallback mode.

#include "chimera:internal/instanced_vertex.glsl"

// written beside each vertex by MeshPool: the quad's texture centre, its block's id and Iris's at_midBlock
layout(location = 6) in vec2 _chimera_aTextureCentre;
layout(location = 7) in int _chimera_aBlock;
layout(location = 8) in int _chimera_aMidBlock;

// what the pack's terrain stage reads in place of a terrain vertex (InstancedTerrainStage)
vec3 chimeraInstancedPosition;
vec2 chimeraInstancedTexCoord;
ivec4 inPositionLight;
vec4 inColor;
int inEntity;
uvec2 inMidTexCoord;
int inMidBlock;
vec3 chimeraInstancedNormal;
vec4 chimeraInstancedTangent;

// remove the component along a smooth normal; with none left, take terrain's reference axis
vec4 _chimera_terrainTangent(vec3 normal) {
    vec3 t = _chimera_tangent.xyz - normal * dot(normal, _chimera_tangent.xyz);
    if (!(dot(t, t) > 1e-8)) {
        vec3 axis = abs(normal.y) < 0.999 ? vec3(0.0, 1.0, 0.0) : vec3(1.0, 0.0, 0.0);
        t = cross(axis, normal);
    }
    return vec4(normalize(t), _chimera_tangent.w);
}

void main() {
    _chimera_instancedVertex();
    #ifdef _FLW_CRUMBLING
    // the breaking overlay's texture, laid by the nearest face as the game's decal is
    flw_vertexTexCoord = _chimera_crumblingCoord;
    #endif

    #ifdef _CHIMERA_COLORWHEEL
    // the fragment stage runs the light shader per pixel where the occlusion here is negative
    _chimera_vertexLight = vec3(flw_vertexLight, -1.0);
    #ifdef _CHIMERA_CORNER_LIGHT
    if (_flw_aNormal.w > 0.5) {
        flw_fragColor = vec4(1.0);
        flw_fragLight = flw_vertexLight;
        flw_shaderLight();
        _chimera_vertexLight = vec3(flw_fragLight, flw_fragColor.r);
    }
    #endif
    #endif

    flw_fragColor = flw_vertexColor;
    #ifdef _CHIMERA_COLORWHEEL
    // the pack's vertex stage reads Flywheel's own values
    flw_fragLight = flw_vertexLight;
    #else
    // the material's light shader, per vertex, as in pack_main.vert
    #ifdef CHIMERA_SEPARATE_AO
    // the pack reads brightness in alpha, independent of the instance's opacity
    flw_fragColor.a = unpackUnorm4x8(uint(_chimera_aSeparateAo)).a;
    #endif
    flw_fragLight = flw_vertexLight;
    flw_shaderLight();
    flw_vertexLight = flw_fragLight;
    #endif

    // camera-relative, as terrain is: the view stays the camera's, and both are near the render origin
    chimeraInstancedPosition = flw_vertexPos.xyz - flw_cameraPos;
    chimeraInstancedTexCoord = flw_vertexTexCoord;
    inColor = flw_fragColor;
    // block light then sky light, a byte each in the fourth word, as a terrain vertex packs them
    ivec2 light = flw_material.useLight ? ivec2(clamp(flw_vertexLight * 256.0, 0.0, 255.0)) : ivec2(240);
    inPositionLight = ivec4(0, 0, 0, light.x | (light.y << 8));
    // Iris's packed mc_Entity for a block, not a fluid
    inEntity = (_chimera_aBlock + 1) << 1;
    // moved as far as the instance moved the texture, as a belt scrolls it
    vec2 centre = _chimera_aTextureCentre + (flw_vertexTexCoord - _flw_aTexCoord);
    inMidTexCoord = uvec2(round(clamp(centre, 0.0, 1.0) * 32768.0));
    inMidBlock = _chimera_aMidBlock;
    chimeraInstancedNormal = flw_vertexNormal;
    chimeraInstancedTangent = _chimera_terrainTangent(flw_vertexNormal);

    #ifdef _CHIMERA_COLORWHEEL
    _chimera_vertexPos = flw_vertexPos;
    _chimera_vertexColor = flw_vertexColor;
    _chimera_vertexTexCoord = flw_vertexTexCoord;
    _chimera_vertexOverlay = flw_vertexOverlay;
    _chimera_vertexNormal = flw_vertexNormal;
    _chimera_vertexTangent = chimeraInstancedTangent;
    #endif

    chimeraPackMain();
}
