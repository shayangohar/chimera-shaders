// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/fog_distance.glsl and internal/diffuse.glsl, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE.

float sphericalDistance(vec3 relativePos) {
    return length(relativePos);
}

float cylindricalDistance(vec3 relativePos) {
    float distXZ = length(relativePos.xz);
    float distY = abs(relativePos.y);
    return max(distXZ, distY);
}

float fogDistance(vec3 relativePos, int fogShape) {
    if (fogShape == 0) {
        return sphericalDistance(relativePos);
    } else {
        return cylindricalDistance(relativePos);
    }
}

float fogDistance(vec3 worldPos, vec3 cameraPos, int fogShape) {
    return fogDistance(worldPos - cameraPos, fogShape);
}

float diffuse(vec3 normal) {
    vec3 n2 = normal * normal * vec3(.6, .25, .8);
    return min(n2.x + n2.y * (3. + normal.y) + n2.z, 1.);
}

float diffuseNether(vec3 normal) {
    vec3 n2 = normal * normal * vec3(.6, .9, .8);
    return min(n2.x + n2.y + n2.z, 1.);
}

float diffuseFromLightDirections(vec3 normal) {
    // We assume the directions are normalized before upload.
    float light0 = max(0.0, dot(flw_light0Direction, normal));
    float light1 = max(0.0, dot(flw_light1Direction, normal));
    return min(1.0, (light0 + light1) * 0.6 + 0.4);
}
