// SPDX-License-Identifier: LGPL-3.0-only

// the mesh's sphere is the unit chain's; the instance stretches it to its length
void flw_transformBoundingSphere(in FlwInstance i, inout vec3 center, inout float radius) {
    center = (i.pose * vec4(0.0, i.span * 0.5, 0.0, 1.0)).xyz;
    radius = i.span * 0.5 + 1.5 / 16.0;
}
