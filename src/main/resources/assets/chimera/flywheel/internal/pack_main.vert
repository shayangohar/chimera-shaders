// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/common.vert, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE. Handing the
// results to a pack's stage as its attributes follows Colorwheel's fallback mode.

#include "chimera:internal/instanced_vertex.glsl"

void main() {
    _chimera_instancedVertex();

    #ifdef FLW_EMBEDDED
    // the light around a moving structure, looked up per vertex: the pack's fragment stage knows nothing of it
    FlwLightAo light;
    if (flw_light(flw_vertexPos.xyz, flw_vertexNormal, light)) {
        flw_vertexLight = max(flw_vertexLight, light.light);
        if (flw_material.ambientOcclusion) {
            flw_vertexColor.rgb *= light.ao;
        }
    }
    #endif

    Position = flw_vertexPos.xyz;
    Color = flw_vertexColor;
    #ifdef _FLW_CRUMBLING
    // the pack's stage samples the breaking texture where the material's would be
    UV0 = _flw_crumblingCoord();
    #else
    UV0 = flw_vertexTexCoord;
    #endif
    // the game's value for no overlay, and its brightest light
    UV1 = flw_material.useOverlay ? flw_vertexOverlay : ivec2(0, 10);
    UV2 = flw_material.useLight ? ivec2(flw_vertexLight * 256.0) : ivec2(240);
    Normal = flw_vertexNormal;
    EntityIds = uvec4(0u);
    MidTexCoord = UV0;
    // no tangent: the pack's stage derives one from the normal
    ChimeraPackedTangent = vec4(0.0);

    chimeraPackMain();
}
