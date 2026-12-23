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
// w is 1 on a face no wider than a block (MeshPool)
layout(location = 5) in vec4 _flw_aNormal;

#ifdef CHIMERA_SEPARATE_AO
layout(location = 10) in int _chimera_aSeparateAo;
#endif

#ifdef FLW_EMBEDDED
struct _ChimeraEmbedding {
    mat4 pose;
    mat3 normal;
};

layout(std430, binding = _CHIMERA_EMBEDDINGS) readonly buffer _ChimeraEmbeddings {
    _ChimeraEmbedding _chimera_embeddings[];
};
#endif

void _chimera_applyInstance(FlwInstance instance, vec3 position) {
    _flw_unpackMaterialProperties(uint(_chimera_draw.x), flw_material);
    flw_vertexId = uint(gl_VertexIndex - _chimera_draw.y);
    flw_vertexPos = vec4(position, 1.0);
    #ifdef CHIMERA_SEPARATE_AO
    flw_vertexColor = vec4(unpackUnorm4x8(uint(_chimera_aSeparateAo)).rgb, _flw_aColor.a);
    #else
    flw_vertexColor = _flw_aColor;
    #endif
    flw_vertexTexCoord = _flw_aTexCoord;
    flw_vertexOverlay = _flw_aOverlay;
    flw_vertexLight = vec2(_flw_aLight) / 256.0;
    flw_vertexNormal = _flw_aNormal.xyz;

    flw_instanceVertex(instance);
}

// the instance drawn, as its instancer numbers it
uint _chimera_instance;

// Flywheel's vertex stage, up to where the vertex stands in the level
void _chimera_instancedVertex() {
    // the instance index includes the draw's first instance, which the breaking overlay uses to pick one
    uint index = uint(gl_InstanceIndex);
    if (_chimera_listed != 0u) index = _chimera_instances[index];
    _chimera_instance = index;
    #ifdef _CHIMERA_MOTION
    bool matched = index < _chimera_history.y;
    if (matched) {
        _chimera_previous = true;
        _chimera_applyInstance(_flw_unpackInstance(_chimera_history.x, index), _flw_aPos);
        flw_materialVertex();
        #ifdef FLW_EMBEDDED
        uint last = _chimera_previousEmbeddings + uint(_chimera_draw.w);
        flw_vertexPos = _chimera_embeddings[last].pose * flw_vertexPos;
        #endif
        _chimera_lastPosition = flw_vertexPos.xyz;
        _chimera_previous = false;
    }
    #endif
    FlwInstance instance = _flw_unpackInstance(uint(_chimera_draw.z), index);

    #ifdef _CHIMERA_PACK
    // transform a second point along U: subtracting the vertex cancels translation and keeps non-uniform scale
    _chimera_tangent = unpackSnorm4x8(uint(_chimera_aTangent));
    _chimera_applyInstance(instance, _flw_aPos + _chimera_tangent.xyz);
    vec3 alongU = flw_vertexPos.xyz;
    #endif
    _chimera_applyInstance(instance, _flw_aPos);
    #ifdef _CHIMERA_PACK
    _chimera_tangent.xyz = alongU - flw_vertexPos.xyz;
    #endif
    flw_materialVertex();

    #ifdef FLW_EMBEDDED
    flw_vertexPos = _chimera_embeddings[_chimera_draw.w].pose * flw_vertexPos;
    flw_vertexNormal = _chimera_embeddings[_chimera_draw.w].normal * flw_vertexNormal;
    #ifdef _CHIMERA_PACK
    _chimera_tangent.xyz = mat3(_chimera_embeddings[_chimera_draw.w].pose) * _chimera_tangent.xyz;
    #endif
    #endif

    #ifdef _CHIMERA_MOTION
    // a new or rebuilt instance has only camera motion
    if (!matched) _chimera_lastPosition = flw_vertexPos.xyz;
    _chimera_writeMotion();
    #endif
    flw_vertexNormal = dot(flw_vertexNormal, flw_vertexNormal) > 1e-8
            ? normalize(flw_vertexNormal) : vec3(0.0, 1.0, 0.0);
}
