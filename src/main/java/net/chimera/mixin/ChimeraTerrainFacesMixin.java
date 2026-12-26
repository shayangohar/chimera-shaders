// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import net.chimera.config.ChimeraConfig;
import net.chimera.render.vertex.TerrainFaces;
import net.vulkanmod.render.vertex.TerrainBufferBuilder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Classifies each quad from its float positions, before the vertex writer packs them. */
@Mixin(value = TerrainBufferBuilder.class, remap = false)
public abstract class ChimeraTerrainFacesMixin implements TerrainFaces.Source {
    @Shadow private int vertexCount;
    @Unique private TerrainFaces chimera$faces;

    @Override
    public void chimera$beginFaces() {
        if (chimera$faces == null) chimera$faces = new TerrainFaces();
        chimera$faces.clear(ChimeraConfig.get().hiddenTerrainCulling());
    }

    @Override
    public TerrainFaces chimera$faces() {
        return chimera$faces;
    }

    @Inject(method = "vertex", at = @At("HEAD"))
    private void chimera$corner(float x, float y, float z, int colour, float u, float v, int light, int normal,
                                 CallbackInfo ci) {
        if (chimera$faces != null) chimera$faces.vertex(vertexCount, x, y, z);
    }
}
