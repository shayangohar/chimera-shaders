// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/api_impl.vert, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

#include "chimera:internal/api.glsl"

#define _CHIMERA_PACK
#ifdef _CHIMERA_MOTION
// last frame's clocks for the instance shader's second run: a part that stays put can still spin
bool _chimera_previous = false;
void _chimera_writeMotion();
vec3 _chimera_lastPosition;
uint _chimera_ticks() { return _chimera_previous ? _chimera_lastTicks : flw_ticks; }
float _chimera_partial() { return _chimera_previous ? _chimera_lastPartial : flw_partialTick; }
float _chimera_ticksF() { return _chimera_previous ? _chimera_lastRenderTicks : flw_renderTicks; }
float _chimera_seconds() { return _chimera_previous ? _chimera_lastRenderSeconds : flw_renderSeconds; }
float _chimera_system() { return _chimera_previous ? _chimera_lastSystemSeconds : flw_systemSeconds; }
uint _chimera_millis() { return _chimera_previous ? _chimera_lastSystemMillis : flw_systemMillis; }
#define flw_ticks _chimera_ticks()
#define flw_partialTick _chimera_partial()
#define flw_renderTicks _chimera_ticksF()
#define flw_renderSeconds _chimera_seconds()
#define flw_systemSeconds _chimera_system()
#define flw_systemMillis _chimera_millis()
#endif

layout(location = 9) in int _chimera_aTangent;
vec4 _chimera_tangent;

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

// the pack's main, renamed; its code follows Flywheel's
void chimeraPackMain();
