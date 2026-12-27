#version 460
#define CHIMERA_DH_QUADS 1
#define CHIMERA_DH_MODELS 2
#define CHIMERA_DH_ORIGINS 3
#include "lod_vertex.glsl"
#include "lod_frame.glsl"

// Boxes such as clouds and beacon beams (LodBoxBuffer): 24 vertices each. Three entries of the origins are the
// group's: where it lies and its light, then the shades of its faces.

layout(binding = 4) uniform sampler2D lightMap;

layout(location = 0) out vec3 position;
layout(location = 1) out vec4 color;

void main() {
    int box = gl_VertexIndex / 24;
    uint face = uint(gl_VertexIndex % 24) / 4u;
    uvec4 first = chimera_dhQuads[box * 2];
    uvec4 second = chimera_dhQuads[box * 2 + 1];
    uint bits = CHIMERA_DH_CORNERS[face] >> (uint(gl_VertexIndex & 3) * 2u);
    vec2 along = vec2(bits & 1u, bits >> 1 & 1u);
    float side = float(face & 1u);
    vec3 corner = face < 2u ? vec3(along.x, side, along.y) : face < 4u ? vec3(along, side) : vec3(side, along.yx);
    vec4 group = chimera_dhOrigins[gl_InstanceIndex];
    position = group.xyz + uintBitsToFloat(first.xyz) + corner * uintBitsToFloat(second.xyz);
    float shade = face < 4u ? chimera_dhOrigins[gl_InstanceIndex + 1][face]
            : chimera_dhOrigins[gl_InstanceIndex + 2][face - 4u];
    uint light = uint(group.w);
    color = unpackUnorm4x8(first.w);
    color.rgb *= shade * textureLod(lightMap, (vec2(light & 15u, light >> 4) + 0.5) / 16.0, 0.0).rgb;
    gl_Position = clip * vec4(position, 1.0);
}
