// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.lib.model.part.ModelTree;
import dev.engine_room.flywheel.lib.model.part.ModelTrees;
import dev.engine_room.flywheel.lib.util.RendererReloadCache;
import java.util.Set;
import java.util.stream.Collectors;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.resources.model.Material;

/** One of the game's models: in one mesh for while nothing moves, which takes one draw, and in its parts. */
record RestingModel(Model whole, ModelTree parts) {
    private static final RendererReloadCache<Key, RestingModel> CACHE = new RendererReloadCache<>(key -> {
        ModelPart root = ModelRecorder.bake(key.layer);
        key.without.forEach(name -> root.getChild(name).visible = false);
        Set<String> paths = key.without.stream().map(name -> "/" + name).collect(Collectors.toSet());
        return new RestingModel(new ModelRecorder().draw(root, key.texture).model(key.material),
                ModelTrees.of(key.layer, paths, key.texture, key.material));
    });

    private record Key(ModelLayerLocation layer, Set<String> without, Material texture, GameModelMaterial material) {
    }

    /** @param without the parts to leave out */
    static RestingModel of(ModelLayerLocation layer, Set<String> without, Material texture,
                           GameModelMaterial material) {
        return CACHE.get(new Key(layer, without, texture, material));
    }
}
