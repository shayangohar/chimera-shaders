// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/common.vert and internal/instancing/main.vert, Copyright (c) 2021-2024
// Jozufozu, MIT; see NOTICE.

#include "chimera:internal/fog_distance.glsl"
#include "chimera:internal/instanced_vertex.glsl"

#ifdef _FLW_CRUMBLING
layout(location = 7) out vec2 _flw_crumblingTexCoord;
#endif

#ifdef _CHIMERA_DEBUG_MODE
// the instance within its instancer, and its mesh by base vertex, as Flywheel's debug views colour them
layout(location = 8) flat out uvec2 _flw_ids;
#endif

void main() {
    _chimera_instancedVertex();

    #ifdef _FLW_CRUMBLING
    _flw_crumblingTexCoord = _flw_crumblingCoord();
    #endif

    #ifdef _CHIMERA_DEBUG_MODE
    _flw_ids = uvec2(uint(gl_InstanceIndex - _chimera_draw.z), uint(_chimera_draw.y));
    #endif

    flw_distance = fogDistance(flw_vertexPos.xyz, flw_cameraPos, flw_fogShape);

    gl_Position = flw_viewProjection * flw_vertexPos;
    // as VulkanMod's own draws see the game's projection (VRenderSystem.applyProjectionMatrix), so instances meet
    // terrain's depth
    gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;
}
