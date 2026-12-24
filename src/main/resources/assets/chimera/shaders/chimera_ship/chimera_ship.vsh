#version 460
// a ship's terrain mesh drawn outside the level; ChunkOffset (ShipPlacement.offset) takes a vertex to where it is from
// the camera, along the ship's axes

layout(binding = 0) uniform ViewUBO {
    mat4 MVP;
    vec4 ChimeraTexCoordShrink;
};

layout(push_constant) uniform Push {
    vec3 ChunkOffset;
};

layout(binding = 3) uniform sampler2D LightMap;

layout(location = 0) in ivec4 inPositionLight; // as chimera_terrain.vsh
layout(location = 1) in vec4 inColor;
layout(location = 2) in uvec2 inUV;

layout(location = 0) out vec4 outVertexColor;
layout(location = 1) out vec2 outTexCoord;
layout(location = 2) out float outVertexDistance;

const float UV_SCALE = 1.0 / 32768.0;
const float POSITION_SCALE = 1.0 / 2048.0;

void main() {
    vec3 position = vec3(inPositionLight.xyz) * POSITION_SCALE + ChunkOffset;
    gl_Position = MVP * vec4(position, 1.0);
    outVertexDistance = length(position);

    vec4 color = inColor;
#ifdef CHIMERA_SEPARATE_AO
    // brightness is in alpha
    color = vec4(color.rgb * color.a, 1.0);
#endif
    uint light = uint(inPositionLight.w);
    outVertexColor = color * texelFetch(LightMap, ivec2((light >> 4u) & 0xFu, (light >> 12u) & 0xFu), 0);

    // the word's step towards the quad's centre, less one sub-texel
    vec2 stepUp = vec2(greaterThan(inUV, uvec2(0x7FFFu))) * 2.0 - 1.0;
    outTexCoord = vec2(inUV & 0x7FFFu) * UV_SCALE - stepUp * ChimeraTexCoordShrink.xy;
}
