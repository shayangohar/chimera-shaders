// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/api_impl.frag, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

#include "chimera:internal/api.glsl"
#include "chimera:internal/light.glsl"
#include "chimera:internal/shade.glsl"

layout(location = 0) in vec4 flw_vertexPos;
layout(location = 1) in vec4 flw_vertexColor;
layout(location = 2) in vec2 flw_vertexTexCoord;
layout(location = 3) flat in ivec2 flw_vertexOverlay;
layout(location = 4) in vec2 flw_vertexLight;
layout(location = 5) in vec3 flw_vertexNormal;
layout(location = 6) in float flw_distance;

// Sable's replacement light shaders read these three; without its scene data an embedding is lit by the level
const uint flw_vertexLightingSceneId = 0u;
const float flw_skyLightScale = 1.0;
#define flw_vertexLightingPos flw_vertexPos

vec4 flw_sampleColor;

bool flw_fragDiffuse;
vec4 flw_fragColor;
ivec2 flw_fragOverlay;
vec2 flw_fragLight;

layout(binding = _CHIMERA_DIFFUSE_TEXTURE) uniform sampler2D flw_diffuseTex;
layout(binding = _CHIMERA_OVERLAY_TEXTURE) uniform sampler2D flw_overlayTex;
layout(binding = _CHIMERA_LIGHT_TEXTURE) uniform sampler2D flw_lightTex;
