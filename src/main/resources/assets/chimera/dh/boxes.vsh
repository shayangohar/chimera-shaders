#version 460
#define CHIMERA_DH_QUADS 1
#define CHIMERA_DH_MODELS 2
#define CHIMERA_DH_ORIGINS 3
#include "lod_vertex.glsl"
#include "lod_box.glsl"
#include "lod_frame.glsl"

// Boxes such as clouds and beacon beams (LodBoxBuffer): 24 vertices each. Three entries of the origins are the
// group's: where it lies and its light, then the shades of its faces.

layout(binding = 4) uniform sampler2D lightMap;

layout(location = 0) out vec3 position;
layout(location = 1) out vec4 color;

void main() {
    ChimeraLodVertex vertex = chimera_lodBoxVertex();
    uint face = vertex.normalIndex;
    float shade = face < 4u ? chimera_dhOrigins[gl_InstanceIndex + 1][face]
            : chimera_dhOrigins[gl_InstanceIndex + 2][face - 4u];
    position = vertex.position;
    color = vertex.color;
    color.rgb *= shade * textureLod(lightMap, (vertex.light + 0.5) / 16.0, 0.0).rgb;
    gl_Position = clip * vec4(position, 1.0);
}
