// Reads one corner of a box such as a cloud or a part of a beacon's beam; comes after lod_vertex.glsl and shares its
// buffers. A box is two uvec4 of the quads: its lowest corner in blocks and its colour, then its size and its
// material. The first of its group's entries in the origins is where the group lies, with the light in w: block, and
// sky times 16. A box has 24 vertices, four a face in the order of normalIndex; a draw's firstInstance is the entry.

ChimeraLodVertex chimera_lodBoxVertex() {
    uint face = uint(gl_VertexIndex % 24) / 4u;
    uvec4 first = chimera_dhQuads[gl_VertexIndex / 24 * 2];
    uvec4 second = chimera_dhQuads[gl_VertexIndex / 24 * 2 + 1];
    uint bits = CHIMERA_DH_CORNERS[face] >> (uint(gl_VertexIndex & 3) * 2u);
    vec2 along = vec2(bits & 1u, bits >> 1 & 1u);
    float side = float(face & 1u);
    vec3 corner = face < 2u ? vec3(along.x, side, along.y) : face < 4u ? vec3(along, side) : vec3(side, along.yx);
    vec4 group = chimera_dhOrigins[gl_InstanceIndex];
    uint light = uint(group.w);
    ChimeraLodVertex vertex;
    vertex.position = group.xyz + uintBitsToFloat(first.xyz) + corner * uintBitsToFloat(second.xyz);
    vertex.color = unpackUnorm4x8(first.w);
    vertex.light = vec2(light & 15u, light >> 4);
    vertex.material = second.w;
    vertex.normalIndex = face;
    vertex.normal = chimera_dhFaceNormal(face);
    vertex.tile = 0u;
    vertex.texCoord = vec2(0.0);
    vertex.flags = 0u;
    vertex.blockId = 0u;
    return vertex;
}
