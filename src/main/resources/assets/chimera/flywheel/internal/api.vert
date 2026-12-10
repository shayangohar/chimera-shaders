// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/api_impl.vert, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

#include "chimera:internal/api.glsl"
#include "chimera:internal/light.glsl"
#include "chimera:internal/shade.glsl"

layout(location = 0) out vec4 flw_vertexPos;
layout(location = 1) out vec4 flw_vertexColor;
layout(location = 2) out vec2 flw_vertexTexCoord;
layout(location = 3) flat out ivec2 flw_vertexOverlay;
layout(location = 4) out vec2 flw_vertexLight;
layout(location = 5) out vec3 flw_vertexNormal;
layout(location = 6) out float flw_distance;

uint flw_vertexId;

layout(std430, binding = _CHIMERA_INSTANCES) readonly buffer _ChimeraInstances {
    uint _chimera_instances[];
};
