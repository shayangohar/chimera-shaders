// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/common.vert, internal/vertex_input.vert and internal/instancing/main.vert,
// Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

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

// Flywheel's vertex stage up to where a vertex stands in the level: the mesh's vertex, through the instance's and
// the material's shaders, and a moving structure's transform.
void _chimera_instancedVertex() {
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
}
