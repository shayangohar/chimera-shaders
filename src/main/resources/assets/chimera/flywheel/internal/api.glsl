// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/api_impl.glsl, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

#include "chimera:internal/material.glsl"

struct FlwLightAo {
    vec2 light;
    float ao;
};

/// Get the light at the given world position relative to flw_renderOrigin from the given normal.
/// This may be interpolated for smooth lighting.
bool flw_light(vec3 worldPos, vec3 normal, out FlwLightAo light);

/// Fetches the light value at the given block position.
/// Returns false if the light for the given block is not available.
bool flw_lightFetch(ivec3 blockPos, out vec2 light);

// Sable replaces Flywheel's light shaders with ones that name a scene and an origin; every scene is the level here
bool flw_light(uint scene, vec3 worldPos, vec3 normal, ivec3 renderOrigin, out FlwLightAo light);
bool flw_light(vec3 worldPos, vec3 normal, ivec3 renderOrigin, out FlwLightAo light);
bool flw_lightFetch(uint scene, ivec3 blockPos, out vec2 light);

// x: the packed material, y: the mesh's first vertex, z: the instancer's first uint, w: the embedding's matrix slot
// history: x the first uint of last frame's poses, y how many instances had one
// listed: 1 when the instances come through the draw's cull list, which starts at its first instance
layout(std140, binding = _CHIMERA_DRAW) uniform _ChimeraDraw {
    ivec4 _chimera_draw;
    uvec2 _chimera_entityIds;
    #ifdef _CHIMERA_MOTION
    uvec2 _chimera_history;
    #endif
    layout(offset = 32) uint _chimera_listed;
    // entityId and blockEntityId of a Colorwheel program (ColorwheelStages)
    layout(offset = 40) ivec2 chimeraVisualIds;
};

FlwMaterial flw_material;
