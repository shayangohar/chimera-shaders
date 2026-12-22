// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/api_impl.frag, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

#include "chimera:internal/api.glsl"

// in front of a Colorwheel program's fragment stage, which ShaderAssembly gives Flywheel's values as inputs

// Sable's replacement light shaders read these three, as in api.frag
const uint flw_vertexLightingSceneId = 0u;
const float flw_skyLightScale = 1.0;
#define flw_vertexLightingPos flw_vertexPos

float flw_distance;
vec4 flw_sampleColor;
bool flw_fragDiffuse;
vec4 flw_fragColor;
ivec2 flw_fragOverlay;
vec2 flw_fragLight;

// the pack's code follows Flywheel's: its overlay sampler's texel (ColorwheelStages) and its main, renamed
vec4 chimeraOverlayAt(ivec2 uv);
void chimeraPackMain();
