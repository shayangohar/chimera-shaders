#version 460
// Minecraft's terrain shading: atlas times vertex colour, cutout and fog

layout(binding = 2) uniform sampler2D Sampler0;

layout(binding = 1) uniform FragmentUBO {
    vec4 FogColor;
    float FogStart;
    float FogEnd;
    float AlphaCutout;
};

layout(location = 0) in vec4 inVertexColor;
layout(location = 1) in vec2 inTexCoord;
layout(location = 2) in float inVertexDistance;

layout(location = 0) out vec4 outFragColor;

void main() {
    vec4 color = texture(Sampler0, inTexCoord) * inVertexColor;
    if (color.a < AlphaCutout) discard;
    outFragColor = inVertexDistance <= FogStart ? color
            : mix(color, FogColor, smoothstep(FogStart, FogEnd, inVertexDistance) * FogColor.a);
}
