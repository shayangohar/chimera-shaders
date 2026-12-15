// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// The bounds are found as in Flywheel's internal/indirect/cull.glsl, Copyright (c) 2021-2024 Jozufozu, MIT;
// see NOTICE.

#include "flywheel:util/matrix.glsl"

bool _chimera_inView(vec3 center, float radius) {
    for (int plane = 0; plane < 4; plane++) {
        if (dot(_chimera_viewPlanes[plane].xyz, center) + _chimera_viewPlanes[plane].w < -radius) return false;
    }
    return true;
}

bool _chimera_meets(float halfSize, vec3 low, vec3 high) {
    return all(greaterThanEqual(high, vec3(-halfSize))) && all(lessThanEqual(low, vec3(halfSize)));
}

// ShadowCullingFrustum.visible over the sphere's box
bool _chimera_casts(vec3 center, float radius) {
    if (_chimera_shadowCounts.z == 0u) return true;
    vec3 low = center - radius;
    vec3 high = center + radius;
    if (!_chimera_meets(_chimera_shadowCube.x, low, high)) return false;
    if (_chimera_shadowCounts.y != 0u && _chimera_meets(_chimera_shadowCube.y, low, high)) return true;
    for (uint index = 0u; index < _chimera_shadowCounts.x; index++) {
        vec4 plane = _chimera_sweepPlanes[index];
        // the corner farthest along the inward normal
        vec3 corner = mix(low, high, greaterThanEqual(plane.xyz, vec3(0.0)));
        if (dot(plane.xyz, corner) + plane.w < 0.0) return false;
    }
    return true;
}

void main() {
    uvec2 job = _chimera_cullJobs[_chimera_shadowCounts.w + gl_WorkGroupID.x];
    _ChimeraCullInstancer instancer = _chimera_cullInstancers[job.x];
    uint index = job.y + gl_LocalInvocationID.x;
    if (index >= instancer.count) return;

    vec3 center = instancer.sphere.xyz;
    float radius = instancer.sphere.w;
    flw_transformBoundingSphere(_flw_unpackInstance(instancer.base, index), center, radius);
    if (instancer.embedding != 0u) {
        transformBoundingSphere(_chimera_embeddings[instancer.embedding - 1u].pose, center, radius);
    }
    radius += _chimera_cameraMargin.w;

    if (_chimera_inView(center, radius)) {
        uint slot = atomicAdd(_chimera_visibleCounts[job.x * 2u], 1u);
        _chimera_visible[instancer.list + slot] = index;
    }
    if (_chimera_casts(center - _chimera_cameraMargin.xyz, radius)) {
        uint slot = atomicAdd(_chimera_visibleCounts[job.x * 2u + 1u], 1u);
        _chimera_visible[instancer.list + instancer.count + slot] = index;
    }
}
