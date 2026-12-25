// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/common.vert, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE. Handing the
// results to a pack's stage as its attributes follows Colorwheel's fallback mode.

#include "chimera:internal/instanced_vertex.glsl"

// the quad's texture centre, written beside each vertex by MeshPool
layout(location = 6) in vec2 _chimera_aTextureCentre;

// what the pack's stage reads as its vertex attributes
vec3 Position;
vec4 Color;
vec2 UV0;
ivec2 UV1;
ivec2 UV2;
vec3 Normal;
uvec4 EntityIds;
vec2 MidTexCoord;
vec4 ChimeraPackedTangent;

void main() {
    _chimera_instancedVertex();

    // the material's light shader, per vertex, as the pack's fragment stage knows nothing of it: its lookups light
    // moving structures, and parts such as curved track whose instances carry no light of their own
    flw_fragColor = flw_vertexColor;
    flw_fragLight = flw_vertexLight;
    flw_shaderLight();
    flw_vertexColor = flw_fragColor;
    flw_vertexLight = flw_fragLight;

    // camera-relative, as Iris's vertices are: a pack may keep only the rotation of its view
    Position = flw_vertexPos.xyz - flw_cameraPos;
    Color = flw_vertexColor;
    #ifdef _FLW_CRUMBLING
    // the pack's stage samples the breaking texture where the material's would be
    UV0 = _chimera_crumblingCoord;
    MidTexCoord = UV0;
    #else
    UV0 = flw_vertexTexCoord;
    #ifdef _CHIMERA_INSTANCE_MID_TEXCOORD
    MidTexCoord = _chimera_instanceMidTexCoord;
    #else
    // moved as far as the instance moved the texture, as a belt scrolls it
    MidTexCoord = _chimera_aTextureCentre + (flw_vertexTexCoord - _flw_aTexCoord);
    #endif
    #endif
    // the game's value for no overlay, and its brightest light
    UV1 = flw_material.useOverlay ? flw_vertexOverlay : ivec2(0, 10);
    UV2 = flw_material.useLight ? ivec2(flw_vertexLight * 256.0) : ivec2(240);
    Normal = flw_vertexNormal;
    EntityIds = uvec4(_chimera_entityIds, _chimera_itemId, 0u);
    ChimeraPackedTangent = _chimera_tangent;

    chimeraPackMain();
}
