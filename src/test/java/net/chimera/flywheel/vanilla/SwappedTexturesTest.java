// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** A resource pack's own chest is one texture; only those beside it are for a mod to swap in. */
final class SwappedTexturesTest {
    private static Set<String> among(String... paths) {
        return SwappedTextures.among(List.of(paths), Set.of("textures/entity/chest/normal.png",
                "textures/entity/bed/red.png")::contains);
    }

    @Test
    void aRepaintedBlockKeepsItsOneTexture() {
        assertEquals(Set.of(), among("textures/entity/chest/normal.png", "textures/entity/bed/red.png",
                "textures/entity/bed/red.png.mcmeta"));
        assertEquals(Set.of(), among("textures/entity/chest/normal_n.png", "textures/entity/chest/normal_s.png"),
                "a shader pack's");
    }

    @Test
    void variantsAndGlowsAreFoundInEachFolder() {
        assertEquals(Set.of("chest/normal_e.png", "chest/normal2.png", "chest/normal.properties"),
                among("textures/entity/chest/normal_e.png", "textures/entity/chest/normal2.png",
                        "textures/entity/chest/normal.properties"));
        assertEquals(Set.of("chest/normal2.png", "bed/red.properties", "signs/oak2.png"),
                among("optifine/random/entity/chest/normal2.png", "optifine/mob/bed/red.properties",
                        "etf/random/entity/signs/oak2.png"));
        assertEquals(Set.of("chest/normal.png"), among("optifine/random/entity/chest/normal.png"),
                "the game has none there");
    }
}
