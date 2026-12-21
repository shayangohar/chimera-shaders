// SPDX-License-Identifier: LGPL-3.0-only AND MIT
// Adapted from Flywheel's internal/diffuse.glsl, Copyright (c) 2021-2024 Jozufozu, MIT; see NOTICE. Prefixed, as
// a Colorwheel program's fragment stage holds a pack's own code too (pack_main.frag).

float _chimera_diffuse(vec3 normal) {
    vec3 n2 = normal * normal * vec3(.6, .25, .8);
    return min(n2.x + n2.y * (3. + normal.y) + n2.z, 1.);
}

float _chimera_diffuseNether(vec3 normal) {
    vec3 n2 = normal * normal * vec3(.6, .9, .8);
    return min(n2.x + n2.y + n2.z, 1.);
}

float _chimera_diffuseFromLightDirections(vec3 normal) {
    // We assume the directions are normalized before upload.
    float light0 = max(0.0, dot(flw_light0Direction, normal));
    float light1 = max(0.0, dot(flw_light1Direction, normal));
    return min(1.0, (light0 + light1) * 0.6 + 0.4);
}
