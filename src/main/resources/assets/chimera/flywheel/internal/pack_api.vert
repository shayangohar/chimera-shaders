// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/api_impl.vert, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

#include "chimera:internal/api.glsl"

// under a shader pack these stay in the vertex stage: the pack's own outputs carry what its fragment stage reads
vec4 flw_vertexPos;
vec4 flw_vertexColor;
vec2 flw_vertexTexCoord;
ivec2 flw_vertexOverlay;
vec2 flw_vertexLight;
vec3 flw_vertexNormal;
float flw_distance;

uint flw_vertexId;

// what a material's light shader writes; here it runs per vertex (pack_main.vert)
vec4 flw_fragColor;
vec2 flw_fragLight;

// and what Sable's replacement light shaders read, as api.frag gives them
const uint flw_vertexLightingSceneId = 0u;
const float flw_skyLightScale = 1.0;
#define flw_vertexLightingPos flw_vertexPos

layout(std430, binding = _CHIMERA_INSTANCES) readonly buffer _ChimeraInstances {
    uint _chimera_instances[];
};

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

// the pack's main, renamed; its code follows Flywheel's
void chimeraPackMain();
