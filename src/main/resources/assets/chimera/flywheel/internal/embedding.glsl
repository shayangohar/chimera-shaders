// SPDX-License-Identifier: LGPL-3.0-only

// light: the level's space to the one this embedding's light is kept in, by rows; the same space but on a ship
// scene: where that light's table starts, 0 being the level's; skyLight: how much of the sky reaches the ship
struct _ChimeraEmbedding {
    mat4 pose;
    mat3 normal;
    mat3x4 light;
    uint scene;
    float skyLight;
};
