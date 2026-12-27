#version 460
#define CHIMERA_DH_QUADS 1
#define CHIMERA_DH_MODELS 2
#define CHIMERA_DH_ORIGINS 3
#include "lod_vertex.glsl"
#include "lod_frame.glsl"

layout(binding = 4) uniform sampler2D lightMap;

layout(location = 0) out vec3 position; // from the camera
layout(location = 1) out vec4 color;
layout(location = 2) out vec2 texCoord;
layout(location = 3) out vec3 inside; // a little below the surface, from the section's corner
layout(location = 4) flat out uvec2 face; // tile and flags

// lays the flat world on a globe, as Distant Horizons' curvature setting asks
vec3 bend(vec3 flatPosition) {
    if (globe == 0.0) return flatPosition;
    float away = length(flatPosition.xz);
    if (away == 0.0) return flatPosition;
    float fromCentre = globe + cameraHeight + flatPosition.y;
    float angle = away / fromCentre;
    float drop = 2.0 * sin(angle * 0.5) * sin(angle * 0.5);
    return vec3(flatPosition.x * sin(angle) / angle, flatPosition.y - fromCentre * drop,
            flatPosition.z * sin(angle) / angle);
}

void main() {
    ChimeraLodVertex vertex = chimera_lodVertex();
    position = bend(vertex.position);
    color = vertex.color;
    color.rgb *= textureLod(lightMap, (vertex.light + 0.5) / 16.0, 0.0).rgb;
    texCoord = vertex.texCoord;
    inside = vertex.position - chimera_dhOrigins[gl_InstanceIndex].xyz - vertex.normal * 0.02;
    face = uvec2(vertex.tile, vertex.flags);
    gl_Position = clip * vec4(position, 1.0);
}
