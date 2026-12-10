// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/common.vert and internal/instancing/main.vert, Copyright (c) 2021-2024
// Jozufozu, MIT; see NOTICE.

#include "chimera:internal/fog_distance.glsl"
#include "chimera:internal/instanced_vertex.glsl"

#ifdef _FLW_CRUMBLING
layout(location = 7) out vec2 _flw_crumblingTexCoord;
#endif

void main() {
    _chimera_instancedVertex();

    #ifdef _FLW_CRUMBLING
    _flw_crumblingTexCoord = _flw_crumblingCoord();
    #endif

    flw_distance = fogDistance(flw_vertexPos.xyz, flw_cameraPos, flw_fogShape);

    // the matrices are the game's under VulkanMod, whose depth already runs from 0 to 1
    gl_Position = flw_viewProjection * flw_vertexPos;
}
