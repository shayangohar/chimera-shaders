#version 460
#include "lod_frame.glsl"
#include "lod_fog.glsl"

layout(location = 0) in vec3 position;
layout(location = 1) in vec4 color;

layout(location = 0) out vec4 result;

void main() {
    result = vec4(fogged(color.rgb, position), color.a * beforeFarPlane(length(position)));
}
