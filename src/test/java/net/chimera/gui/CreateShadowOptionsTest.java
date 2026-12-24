// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.chimera.config.CreateShadows;
import net.chimera.render.PackCreateShadows;
import net.chimera.render.shader.InstancedPasses.Casters;
import net.chimera.shaderpack.ShadowCasterDirectives;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Create's shadow options do what they say, and their tooltips say who decides. */
final class CreateShadowOptionsTest {
    /** Complementary's defaults, whose map reaches 192 blocks. */
    private static final PackCreateShadows PACK = pack(true, false, 24, 192);

    private static final Component NO_SHADOWS = Component.translatable("options.chimera.createShadows.noShadows");

    private final JsonObject english = english();

    CreateShadowOptionsTest() throws IOException {}

    private static PackCreateShadows pack(boolean entities, boolean blockEntities, int distance, int reach) {
        return new PackCreateShadows(new Casters(entities, blockEntities, false, false), distance, reach);
    }

    @Test
    void theChoiceReplacesThePacksOwnSettings() {
        Casters none = Casters.of(directives(false, false));
        Casters contraptions = Casters.of(directives(true, false));
        assertEquals(contraptions, contraptions.under(CreateShadows.PACK));
        assertFalse(none.under(CreateShadows.PACK).any());
        assertFalse(contraptions.under(CreateShadows.OFF).entities());
        assertEquals(new Casters(true, false, false, false), none.under(CreateShadows.CONTRAPTIONS));
        assertEquals(new Casters(true, true, false, false), none.under(CreateShadows.ALL));
    }

    @Test
    void theChoiceForCreateLeavesTheGamesOwnToThePack() {
        Casters all = Casters.of(directives(true, true));
        assertEquals(new Casters(false, false, true, true), all.under(CreateShadows.OFF));
        assertEquals(new Casters(true, false, true, true), all.under(CreateShadows.CONTRAPTIONS));
        assertEquals(new Casters(true, true, true, false),
                Casters.of(directives(true, false)).under(CreateShadows.ALL));
        assertEquals(new Casters(true, true, false, true),
                Casters.of(directives(false, true)).under(CreateShadows.ALL));
    }

    /** Solas and Miniature cast no entity or block entity by default. */
    @Test
    void theDistanceNeedsSomethingThatCasts() {
        PackCreateShadows none = pack(false, false, 10, 192);
        assertTrue(CreateShadowOptions.noneCast(CreateShadows.PACK, none));
        assertFalse(CreateShadowOptions.noneCast(CreateShadows.ALL, none));
        assertFalse(CreateShadowOptions.noneCast(CreateShadows.PACK, PACK));
        assertTrue(CreateShadowOptions.noneCast(CreateShadows.OFF, PACK));
        assertTrue(CreateShadowOptions.noneCast(CreateShadows.OFF, null));
        assertFalse(CreateShadowOptions.noneCast(CreateShadows.PACK, null), "set for the next pack");
    }

    @Test
    void theShadowsTooltipSaysWhoDecides() {
        assertEquals("Following the pack: only contraptions cast shadows.", shadows(CreateShadows.PACK, PACK));
        assertEquals("Following the pack: all parts cast shadows.",
                shadows(CreateShadows.PACK, pack(true, true, 24, 192)));
        assertEquals("Following the pack: all parts but contraptions cast shadows.",
                shadows(CreateShadows.PACK, pack(false, true, 24, 192)));
        assertEquals("Following the pack: no parts cast shadows.",
                shadows(CreateShadows.PACK, pack(false, false, 24, 192)));
        assertEquals("Overriding the pack: no parts cast shadows.", shadows(CreateShadows.OFF, PACK));
        assertEquals("Overriding the pack: only contraptions cast shadows.",
                shadows(CreateShadows.CONTRAPTIONS, PACK));
        assertEquals("Overriding the pack: all parts cast shadows.", shadows(CreateShadows.ALL, PACK));
        assertEquals("This pack draws no shadows.", shadows(CreateShadows.ALL, null));
    }

    @Test
    void theDistanceTooltipSaysHowFarAndWhoDecides() {
        assertEquals("Following the pack: up to 24 blocks.", distance(0, PACK));
        assertEquals("Overriding the pack: up to 64 blocks.", distance(64, PACK));
        assertEquals("Overriding the pack: up to 192 blocks, where its shadows end.", distance(192, PACK));
        assertEquals("Overriding the pack: up to 192 blocks, where its shadows end.", distance(256, PACK),
                "saved under a pack that reaches farther");
        assertEquals("This pack draws no shadows.", distance(64, null));
        assertEquals("Follow Pack", text(CreateShadowOptions.distanceText(0, PACK)));
        assertEquals("64 blocks", text(CreateShadowOptions.distanceText(64, PACK)));
    }

    @Test
    void theSliderEndsWhereThePacksShadowsDo() {
        assertEquals(192, CreateShadowOptions.most(PACK));
        PackCreateShadows uneven = pack(true, true, 105, 105);
        assertEquals(112, CreateShadowOptions.most(uneven), "the step that covers it");
        assertEquals("105 blocks", text(CreateShadowOptions.distanceText(112, uneven)));
        assertEquals("Overriding the pack: up to 105 blocks, where its shadows end.", distance(112, uneven));
        assertEquals(512, CreateShadowOptions.most(pack(true, true, 128, 1024)));
        assertEquals(512, CreateShadowOptions.most(null), "no pack to end it");
    }

    @Test
    void everythingElseThePageShowsHasAText() {
        for (CreateShadows choice : CreateShadows.values()) {
            String key = "options.chimera.createShadows." + PerformancePage.key(choice);
            assertTrue(english.has(key), key);
        }
        for (String key : List.of("options.chimera.createShadows", "options.chimera.createShadows.tooltip",
                "options.chimera.createShadows.noPack", "options.chimera.createShadows.maxDistance",
                "options.chimera.createShadows.instancing", "options.chimera.createShadowDistance",
                "options.chimera.createShadowDistance.tooltip", "options.chimera.createShadowDistance.culling",
                "options.chimera.createShadowDistance.none")) {
            assertTrue(english.has(key), key);
        }
    }

    private String shadows(CreateShadows choice, PackCreateShadows pack) {
        return text(CreateShadowOptions.shadowsState(choice, pack, NO_SHADOWS));
    }

    private String distance(int blocks, PackCreateShadows pack) {
        return text(CreateShadowOptions.distanceState(blocks, pack, NO_SHADOWS));
    }

    /** As the game shows it, from the mod's own language file. */
    private String text(Component component) {
        TranslatableContents contents = (TranslatableContents) component.getContents();
        Object[] parts = Arrays.stream(contents.getArgs())
                .map(part -> part instanceof Component inner ? text(inner) : part).toArray();
        return String.format(english.get(contents.getKey()).getAsString(), parts);
    }

    private static ShadowCasterDirectives directives(boolean entities, boolean blockEntities) {
        return new ShadowCasterDirectives(true, true, entities, false, blockEntities, false, List.of());
    }

    private static JsonObject english() throws IOException {
        try (InputStream stream =
                CreateShadowOptionsTest.class.getResourceAsStream("/assets/chimera/lang/en_us.json")) {
            return JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
