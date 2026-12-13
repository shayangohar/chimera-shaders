// SPDX-License-Identifier: LGPL-3.0-only
// Create's chain conveyor chain, as ChainConveyorRenderer.renderChain draws it, from a unit mesh: two crossed planes,
// each both ways round, running up +Y from the origin with a radius of 1. A vertex's U is its plane's minimum (0) or
// maximum (1) U, its V the chain's top (0) or bottom (1); its plane is the second where x is not zero.

// Create's MIP_DISTANCE: from here on the thinner chain samples one texel row and stops scrolling
const float _CHIMERA_CHAIN_FAR = 48.0;

// the quad's texture centre, which the mesh's own UVs cannot give once the chain is stretched (pack_main.vert)
#define _CHIMERA_INSTANCE_MID_TEXCOORD
vec2 _chimera_instanceMidTexCoord;

void flw_instanceVertex(in FlwInstance i) {
    bool far = distance(flw_cameraPos, i.middle) >= _CHIMERA_CHAIN_FAR;
    float radius = far ? 1.0 / 16.0 : 1.5 / 16.0;
    float second = abs(flw_vertexPos.x) > 0.5 ? 1.0 : 0.0;
    vec2 corner = flw_vertexTexCoord;

    flw_vertexPos = i.pose * vec4(flw_vertexPos.x * radius, flw_vertexPos.y * i.span, flw_vertexPos.z * radius, 1.0);
    flw_vertexNormal = mat3(i.pose) * flw_vertexNormal;

    float animation = fract(flw_renderTicks * i.scroll) - 0.5;
    vec2 minUv = far ? vec2(3.0 / 16.0, 0.0) : vec2(second * 3.0 / 16.0, animation);
    vec2 maxUv = far ? vec2(4.0 / 16.0, 1.0 / 16.0) : vec2(minUv.x + 3.0 / 16.0, i.span + animation);
    flw_vertexTexCoord = mix(minUv, maxUv, corner);
    _chimera_instanceMidTexCoord = (minUv + maxUv) * 0.5;

    // the far conveyor's light at the top, this one's at the bottom
    vec2 light = corner.y < 0.5 ? i.endLight : i.light;
    flw_vertexLight = max(light / 256.0, flw_vertexLight);
}
