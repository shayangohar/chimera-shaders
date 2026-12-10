// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/common.vert and internal/instancing/main.vert, Copyright (c) 2021-2024
// Jozufozu, MIT; see NOTICE. Handing the results to a pack's stage as its attributes follows Colorwheel's
// fallback mode.

#include "chimera:internal/fog_distance.glsl"
#include "chimera:internal/light.glsl"
#include "chimera:internal/crumbling.glsl"

// Mojang's NEW_ENTITY vertex, which Flywheel's meshes are written as
layout(location = 0) in vec3 _flw_aPos;
layout(location = 1) in vec4 _flw_aColor;
layout(location = 2) in vec2 _flw_aTexCoord;
layout(location = 3) in ivec2 _flw_aOverlay;
layout(location = 4) in ivec2 _flw_aLight;
layout(location = 5) in vec3 _flw_aNormal;

#ifdef FLW_EMBEDDED
struct _ChimeraEmbedding {
    mat4 pose;
    mat3 normal;
};

layout(std430, binding = _CHIMERA_EMBEDDINGS) readonly buffer _ChimeraEmbeddings {
    _ChimeraEmbedding _chimera_embeddings[];
};
#endif

void main() {
    _flw_unpackMaterialProperties(uint(_chimera_draw.x), flw_material);

    // the instance index includes the draw's first instance, which the breaking overlay uses to pick one
    FlwInstance instance = _flw_unpackInstance(uint(gl_InstanceIndex));

    flw_vertexId = uint(gl_VertexIndex - _chimera_draw.y);

    flw_vertexPos = vec4(_flw_aPos, 1.0);
    flw_vertexColor = _flw_aColor;
    flw_vertexTexCoord = _flw_aTexCoord;
    flw_vertexOverlay = _flw_aOverlay;
    flw_vertexLight = vec2(_flw_aLight) / 256.0;
    flw_vertexNormal = _flw_aNormal;

    flw_instanceVertex(instance);
    flw_materialVertex();

    #ifdef FLW_EMBEDDED
    flw_vertexPos = _chimera_embeddings[_chimera_draw.w].pose * flw_vertexPos;
    flw_vertexNormal = _chimera_embeddings[_chimera_draw.w].normal * flw_vertexNormal;
    #endif

    flw_vertexNormal = normalize(flw_vertexNormal);

    flw_distance = fogDistance(flw_vertexPos.xyz, flw_cameraPos, flw_fogShape);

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
    UV0 = getCrumblingTexCoord();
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
