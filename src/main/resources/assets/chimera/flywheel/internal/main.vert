// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/common.vert, internal/vertex_input.vert and internal/instancing/main.vert,
// Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

#include "chimera:internal/fog_distance.glsl"
#include "chimera:internal/light.glsl"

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

#ifdef _FLW_CRUMBLING
layout(location = 7) out vec2 _flw_crumblingTexCoord;

const int DOWN = 0;
const int UP = 1;
const int NORTH = 2;
const int SOUTH = 3;
const int WEST = 4;
const int EAST = 5;

// based on net.minecraftforge.client.ForgeHooksClient.getNearestStable
int getNearestFacing(vec3 normal) {
    float maxAlignment = -2;
    int face = 2;

    // Calculate the alignment of the normal vector with each axis.
    // Note that `-dot(normal, axis) == dot(normal, -axis)`.
    vec3 alignment = vec3(
    dot(normal, vec3(1., 0., 0.)),
    dot(normal, vec3(0., 1., 0.)),
    dot(normal, vec3(0., 0., 1.))
    );

    if (-alignment.y > maxAlignment) {
        maxAlignment = -alignment.y;
        face = DOWN;
    }
    if (alignment.y > maxAlignment) {
        maxAlignment = alignment.y;
        face = UP;
    }
    if (-alignment.z > maxAlignment) {
        maxAlignment = -alignment.z;
        face = NORTH;
    }
    if (alignment.z > maxAlignment) {
        maxAlignment = alignment.z;
        face = SOUTH;
    }
    if (-alignment.x > maxAlignment) {
        maxAlignment = -alignment.x;
        face = WEST;
    }
    if (alignment.x > maxAlignment) {
        maxAlignment = alignment.x;
        face = EAST;
    }

    return face;
}

vec2 getCrumblingTexCoord() {
    switch (getNearestFacing(flw_vertexNormal)) {
        case DOWN: return vec2(flw_vertexPos.x, -flw_vertexPos.z);
        case UP: return vec2(flw_vertexPos.x, flw_vertexPos.z);
        case NORTH: return vec2(-flw_vertexPos.x, -flw_vertexPos.y);
        case SOUTH: return vec2(flw_vertexPos.x, -flw_vertexPos.y);
        case WEST: return vec2(-flw_vertexPos.z, -flw_vertexPos.y);
        case EAST: return vec2(flw_vertexPos.z, -flw_vertexPos.y);
    }

    // default to north
    return vec2(-flw_vertexPos.x, -flw_vertexPos.y);
}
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

    #ifdef _FLW_CRUMBLING
    _flw_crumblingTexCoord = getCrumblingTexCoord();
    #endif

    #ifdef FLW_EMBEDDED
    flw_vertexPos = _chimera_embeddings[_chimera_draw.w].pose * flw_vertexPos;
    flw_vertexNormal = _chimera_embeddings[_chimera_draw.w].normal * flw_vertexNormal;
    #endif

    flw_vertexNormal = normalize(flw_vertexNormal);

    flw_distance = fogDistance(flw_vertexPos.xyz, flw_cameraPos, flw_fogShape);

    gl_Position = flw_viewProjection * flw_vertexPos;
    // the matrices are the game's, with depth from -1 to 1; Vulkan's runs from 0 to 1
    gl_Position.z = (gl_Position.z + gl_Position.w) * 0.5;
}
