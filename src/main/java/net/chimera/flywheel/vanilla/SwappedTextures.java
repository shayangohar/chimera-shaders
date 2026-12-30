// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.Material;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;

/**
 * Finds the textures a resource pack brings for a mod such as Entity Texture Features to draw in place of a block's
 * own or over it, by place, name or chance. An instance keeps the one texture it was baked with.
 */
final class SwappedTextures {
    private static final String GAME = "textures/entity/";
    private static final List<String> FOLDERS = List.of(GAME, "optifine/random/entity/", "optifine/mob/",
            "etf/random/entity/");
    /** Under those folders; null until asked for with the resources as they are. */
    private static Set<String> found;

    private SwappedTextures() {
    }

    static void forget() {
        found = null;
    }

    /** Whether any starts with {@code textures}, a path under one of those folders; false for null. */
    static boolean of(String textures) {
        // without such a mod the game's sheet is all there is
        if (textures == null || !OtherMixins.injectInto(Material.class, Object.class)) return false;
        if (found == null) {
            var vanilla = Minecraft.getInstance().getVanillaPackResources();
            var paths = new HashSet<String>();
            for (String folder : FOLDERS) {
                Minecraft.getInstance().getResourceManager().listResources(folder.substring(0, folder.length() - 1),
                        name -> name.getNamespace().equals(ResourceLocation.DEFAULT_NAMESPACE))
                        .keySet().forEach(name -> paths.add(name.getPath()));
            }
            found = among(paths, path -> vanilla.getResource(PackType.CLIENT_RESOURCES,
                    ResourceLocation.withDefaultNamespace(path)) != null);
        }
        return found.stream().anyMatch(path -> path.startsWith(textures));
    }

    /** What of {@code paths} is neither the {@code game}'s own nor a shader pack's material map, without its folder. */
    static Set<String> among(Collection<String> paths, Predicate<String> game) {
        var swapped = new HashSet<String>();
        for (String path : paths) {
            boolean texture = path.endsWith(".png") && !path.endsWith("_n.png") && !path.endsWith("_s.png");
            if (!texture && !path.endsWith(".properties")) continue;
            FOLDERS.stream().filter(path::startsWith).filter(folder -> !folder.equals(GAME) || !game.test(path))
                    .forEach(folder -> swapped.add(path.substring(folder.length())));
        }
        return swapped;
    }
}
