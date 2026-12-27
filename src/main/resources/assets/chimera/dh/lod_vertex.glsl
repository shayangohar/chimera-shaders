// Reads one corner of a Distant Horizons quad; the layout is EDhApiTerrainVertexFormat's compact one.
//
// The stage that includes this first defines the bindings of three storage buffers in set 0:
//   CHIMERA_DH_QUADS    the quad records, two uvec4 a quad
//   CHIMERA_DH_MODELS   the model table, four uvec4 a model quad
//   CHIMERA_DH_ORIGINS  each section's lowest corner relative to the camera, in blocks; w is unused
// A draw's vertexOffset is four times its first quad's number in the buffer, its firstInstance the section's
// number, and it has no vertex input. A stage without gl_VertexIndex defines CHIMERA_DH_NO_VERTEX_INDEX. One that
// defines CHIMERA_DH_FULL_FLUIDS gets fluids as high as their blocks, as Iris's packs know them: many lower water
// themselves.

layout(std430, binding = CHIMERA_DH_QUADS) readonly buffer ChimeraDhQuads {
    uvec4 chimera_dhQuads[];
};
layout(std430, binding = CHIMERA_DH_MODELS) readonly buffer ChimeraDhModels {
    uvec4 chimera_dhModels[];
};
layout(std430, binding = CHIMERA_DH_ORIGINS) readonly buffer ChimeraDhOrigins {
    vec4 chimera_dhOrigins[];
};

// texCoord covers the texture once, and its clear texels are holes; without it texCoord is in blocks and repeats
const uint CHIMERA_DH_WHOLE_TEXTURE = 1u;
// a block's model, not the face of a column
const uint CHIMERA_DH_MODEL_QUAD = 2u;

struct ChimeraLodVertex {
    vec3 position; // relative to the camera, in blocks
    vec4 color; // tint and face shading included; alpha is below one on water and glass
    vec2 light; // block light, then sky light, each 0 to 15
    uint material; // EDhApiBlockMaterial's index
    uint normalIndex; // 0 down, 1 up, 2 north, 3 south, 4 west, 5 east
    vec3 normal;
    uint tile; // in the block texture atlas, 256 a row; 0 for none
    vec2 texCoord; // 0 without a tile, but on a model
    uint flags; // CHIMERA_DH_*
    uint blockId; // what Chimera's engine gave this block state
};

// widened sideways by this many blocks, which hides the seams between quads of different sizes
const float CHIMERA_DH_WIDENING = 0.01;
// how much nearer flat models lie than what is behind them
const float CHIMERA_DH_FLAT_PULL = 0.001;

// a face's corners, two bits a corner: the low one along its width, the high one along its height
uint chimera_dhCorners(uint face) {
    // AMD would read an array from memory, for each vertex
    return (face < 4u ? 0x2D78782Du : 0x1EB4u) >> (face & 3u) * 8u;
}

int chimera_dhSigned(uint word, int start, int bits) {
    return bitfieldExtract(int(word), start, bits);
}

vec3 chimera_dhFaceNormal(uint face) {
    float side = (face & 1u) == 0u ? -1.0 : 1.0;
    return face < 2u ? vec3(0.0, side, 0.0) : face < 4u ? vec3(0.0, 0.0, side) : vec3(side, 0.0, 0.0);
}

// octahedral, a byte an axis; the two bytes round the middle both stand for zero
vec3 chimera_dhNormal(uint packedNormal) {
    vec2 axes = vec2(packedNormal & 255u, packedNormal >> 8 & 255u) / 127.5 - 1.0;
    axes *= step(0.004, abs(axes));
    vec3 normal = vec3(axes, 1.0 - abs(axes.x) - abs(axes.y));
    if (normal.z < 0.0) {
        normal.xy = (1.0 - abs(normal.yx)) * mix(vec2(-1.0), vec2(1.0), greaterThanEqual(normal.xy, vec2(0.0)));
    }
    return normalize(normal);
}

// as Minecraft lays a texture on a full block
vec2 chimera_dhColumnTexture(uint face, vec2 along, vec3 position, bool whole) {
    bool mirrored = face == 2u || face == 5u;
    if (whole) return vec2(mirrored ? 1.0 - along.x : along.x, 1.0 - along.y);
    if (face < 2u) return vec2(position.x, face == 0u ? 1.0 - position.z : position.z);
    float across = face < 4u ? position.x : position.z;
    return vec2(mirrored ? 1.0 - across : across, 1.0 - position.y);
}

// a face of a column, a section's own position in blocks
void chimera_dhColumnQuad(inout ChimeraLodVertex vertex, uvec4 first, uvec4 second, uint corner) {
    uint face = vertex.normalIndex;
    uint bits = chimera_dhCorners(face) >> (corner * 2u);
    vec2 along = vec2(bits & 1u, bits >> 1 & 1u);
    vec2 size = vec2(first.z & 0xFFFFu, first.z >> 16) * along;
    // columns are a power of two wide, and as tall as they are
    float width = uintBitsToFloat(((second.w >> 16 & 255u) + 127u) << 23);
    vec3 scale = vec3(width, 1.0, width);
    vec3 reach = face < 2u ? vec3(size.x, 0.0, size.y) : face < 4u ? vec3(size, 0.0) : vec3(0.0, size.yx);
    vec3 position = (vertex.position + reach) * scale;
    position.y -= float(second.y >> (corner * 8u) & 255u) / 256.0;
    vertex.color = unpackUnorm4x8(along.y > 0.0 ? first.w : second.x);
    vertex.normal = chimera_dhFaceNormal(face);
    bool whole = (second.w >> 8 & 16u) != 0u;
    vertex.flags = whole ? CHIMERA_DH_WHOLE_TEXTURE : 0u;
    // most have none, being far away
    if (vertex.tile != 0u) vertex.texCoord = chimera_dhColumnTexture(face, along, position, whole);
    vec2 outwards = along * 2.0 - 1.0;
    position.xz += CHIMERA_DH_WIDENING
            * (face < 2u ? outwards : face < 4u ? vec2(outwards.x, 0.0) : vec2(0.0, outwards.x));
    vertex.position = position;
}

// a face of a block's model
void chimera_dhModelQuad(inout ChimeraLodVertex vertex, uvec4 first, uvec4 second, uint corner) {
    uvec4 model = chimera_dhModels[first.z * 4u + corner];
    vec3 inside = vec3(chimera_dhSigned(model.x, 0, 16) + chimera_dhSigned(second.x, 0, 10),
            chimera_dhSigned(model.x, 16, 16) + chimera_dhSigned(second.x, 10, 10),
            chimera_dhSigned(model.y, 0, 16) + chimera_dhSigned(second.x, 20, 10));
    if (second.y != 0u) {
        // nothing stands out of the water round the model
        vec4 drops = vec4(second.y & 255u, second.y >> 8 & 255u, second.y >> 16 & 255u, second.y >> 24);
        vec2 at = inside.xz / 256.0;
        vec2 northSouth = mix(drops.xz, drops.yw, at.x);
        inside.y = min(inside.y, floor(256.5 - mix(northSouth.x, northSouth.y, at.y)));
    }
    vertex.position += inside / 256.0;
    vertex.color = unpackUnorm4x8(first.w);
    vertex.normal = chimera_dhNormal(model.z);
    vertex.texCoord = vec2(model.y >> 16 & 255u, model.y >> 24) / 255.0;
    vertex.flags = CHIMERA_DH_WHOLE_TEXTURE | CHIMERA_DH_MODEL_QUAD;
}

ChimeraLodVertex chimera_lodVertexAt(int index, int section) {
    int quad = index >> 2;
    uint corner = uint(index & 3);
    uvec4 first = chimera_dhQuads[quad * 2];
    uvec4 second = chimera_dhQuads[quad * 2 + 1];
#ifdef CHIMERA_DH_FULL_FLUIDS
    second.y = 0u;
#endif
    ChimeraLodVertex vertex;
    vertex.position = vec3(first.x & 0xFFFFu, first.x >> 16, first.y & 0xFFFFu);
    vertex.tile = first.y >> 16;
    vertex.light = vec2(second.w >> 4 & 15u, second.w & 15u);
    vertex.normalIndex = second.w >> 8 & 7u;
    vertex.material = second.z >> 24;
    vertex.blockId = second.z & 0xFFFFFFu;
    vertex.flags = 0u;
    vertex.texCoord = vec2(0.0);
    vec3 origin = chimera_dhOrigins[section].xyz;
    if ((second.w >> 8 & 8u) != 0u) {
        chimera_dhModelQuad(vertex, first, second, corner);
        vertex.position += origin;
        if ((second.w >> 8 & 32u) != 0u) vertex.position *= 1.0 - CHIMERA_DH_FLAT_PULL;
    } else {
        chimera_dhColumnQuad(vertex, first, second, corner);
        vertex.position += origin;
    }
    return vertex;
}

#ifndef CHIMERA_DH_NO_VERTEX_INDEX
ChimeraLodVertex chimera_lodVertex() {
    return chimera_lodVertexAt(gl_VertexIndex, gl_InstanceIndex);
}
#endif
