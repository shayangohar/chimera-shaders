// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/common.vert, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

// where the block-breaking overlay's texture lies on a vertex, as the game's decal lays it by the nearest face
#ifdef _FLW_CRUMBLING
vec2 _chimera_crumblingCoord;

const int _FLW_FACE_DOWN = 0;
const int _FLW_FACE_UP = 1;
const int _FLW_FACE_NORTH = 2;
const int _FLW_FACE_SOUTH = 3;
const int _FLW_FACE_WEST = 4;
const int _FLW_FACE_EAST = 5;

// based on net.minecraftforge.client.ForgeHooksClient.getNearestStable
int _flw_nearestFacing(vec3 normal) {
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
        face = _FLW_FACE_DOWN;
    }
    if (alignment.y > maxAlignment) {
        maxAlignment = alignment.y;
        face = _FLW_FACE_UP;
    }
    if (-alignment.z > maxAlignment) {
        maxAlignment = -alignment.z;
        face = _FLW_FACE_NORTH;
    }
    if (alignment.z > maxAlignment) {
        maxAlignment = alignment.z;
        face = _FLW_FACE_SOUTH;
    }
    if (-alignment.x > maxAlignment) {
        maxAlignment = -alignment.x;
        face = _FLW_FACE_WEST;
    }
    if (alignment.x > maxAlignment) {
        maxAlignment = alignment.x;
        face = _FLW_FACE_EAST;
    }

    return face;
}

vec2 _flw_crumblingCoord() {
    switch (_flw_nearestFacing(flw_vertexNormal)) {
        case _FLW_FACE_DOWN: return vec2(flw_vertexPos.x, -flw_vertexPos.z);
        case _FLW_FACE_UP: return vec2(flw_vertexPos.x, flw_vertexPos.z);
        case _FLW_FACE_NORTH: return vec2(-flw_vertexPos.x, -flw_vertexPos.y);
        case _FLW_FACE_SOUTH: return vec2(flw_vertexPos.x, -flw_vertexPos.y);
        case _FLW_FACE_WEST: return vec2(-flw_vertexPos.z, -flw_vertexPos.y);
        case _FLW_FACE_EAST: return vec2(flw_vertexPos.z, -flw_vertexPos.y);
    }

    // default to north
    return vec2(-flw_vertexPos.x, -flw_vertexPos.y);
}
#endif
