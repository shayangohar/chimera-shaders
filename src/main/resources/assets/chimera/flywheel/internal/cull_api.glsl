// SPDX-License-Identifier: LGPL-3.0-only

// what the instance culling pass reads and writes; the instance type's struct and reader follow
layout(local_size_x = 64) in;

layout(std430, binding = 0) readonly buffer _ChimeraInstances {
    uint _chimera_instances[];
};

struct _ChimeraEmbedding {
    mat4 pose;
    mat3 normal;
};

layout(std430, binding = 1) readonly buffer _ChimeraEmbeddings {
    _ChimeraEmbedding _chimera_embeddings[];
};

// one per work group: the instancer, and its first instance the group tests
layout(std430, binding = 2) readonly buffer _ChimeraCullJobs {
    uvec2 _chimera_cullJobs[];
};

// embedding is its matrix index plus one, 0 outside one; the shadow list follows the main list
struct _ChimeraCullInstancer {
    vec4 sphere;
    uint base;
    uint count;
    uint embedding;
    uint list;
};

layout(std430, binding = 3) readonly buffer _ChimeraCullInstancers {
    _ChimeraCullInstancer _chimera_cullInstancers[];
};

layout(std430, binding = 4) writeonly buffer _ChimeraVisible {
    uint _chimera_visible[];
};

// two per instancer: how many of its instances the main view and the shadow volume keep
layout(std430, binding = 5) buffer _ChimeraVisibleCounts {
    uint _chimera_visibleCounts[];
};

layout(std140, binding = 6) uniform _ChimeraCullValues {
    // inward and normalised, against the render origin
    vec4 _chimera_viewPlanes[4];
    // camera-relative, as ShadowCullingFrustum holds them
    vec4 _chimera_sweepPlanes[16];
    // xyz: the camera against the render origin; w: the margin, in blocks
    vec4 _chimera_cameraMargin;
    // x: the outer cube's half size; y: the safe zone's
    vec4 _chimera_shadowCube;
    // x: sweep planes; y: 1 with a safe zone; z: 1 when the shadow volume culls; w: this dispatch's first job
    uvec4 _chimera_shadowCounts;
};
