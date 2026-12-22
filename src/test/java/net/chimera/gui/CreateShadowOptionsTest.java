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
    private static final PackCreateShadows PACK = new PackCreateShadows(new Casters(true, false), 24, 192);

    private final JsonObject english = english();

    CreateShadowOptionsTest() throws IOException {}

    @Test
    void theChoiceReplacesThePacksOwnSettings() {
        ShadowCasterDirectives none = directives(false, false);
        ShadowCasterDirectives contraptions = directives(true, false);
        assertEquals(new Casters(true, false), Casters.of(CreateShadows.PACK, contraptions));
        assertFalse(Casters.of(CreateShadows.PACK, none).any());
        assertFalse(Casters.of(CreateShadows.OFF, contraptions).any());
        assertEquals(new Casters(true, false), Casters.of(CreateShadows.CONTRAPTIONS, none));
        assertEquals(new Casters(true, true), Casters.of(CreateShadows.ALL, none));
    }

    @Test
    void theShadowsTooltipSaysWhoDecides() {
        assertEquals("Following the pack: only contraptions cast shadows.", shadows(CreateShadows.PACK, PACK));
        assertEquals("Following the pack: all parts cast shadows.",
                shadows(CreateShadows.PACK, new PackCreateShadows(new Casters(true, true), 24, 192)));
        assertEquals("Following the pack: all parts but contraptions cast shadows.",
                shadows(CreateShadows.PACK, new PackCreateShadows(new Casters(false, true), 24, 192)));
        assertEquals("Following the pack: no parts cast shadows.",
                shadows(CreateShadows.PACK, new PackCreateShadows(new Casters(false, false), 24, 192)));
        assertEquals("Overriding the pack: no parts cast shadows.", shadows(CreateShadows.OFF, PACK));
        assertEquals("Overriding the pack: only contraptions cast shadows.",
                shadows(CreateShadows.CONTRAPTIONS, PACK));
        assertEquals("Overriding the pack: all parts cast shadows.", shadows(CreateShadows.ALL, PACK));
        assertEquals("This pack draws no shadows.", shadows(CreateShadows.ALL, null));
        assertEquals("Needs a shader pack.",
                text(CreateShadowOptions.shadowsState(CreateShadows.PACK, false, null)));
    }

    @Test
    void theDistanceTooltipSaysHowFarAndWhoDecides() {
        assertEquals("Following the pack: up to 24 blocks.", distance(0, PACK));
        assertEquals("Overriding the pack: up to 64 blocks.", distance(64, PACK));
        assertEquals("Overriding the pack: up to 192 blocks, where its shadows end.", distance(192, PACK));
        assertEquals("Overriding the pack: up to 192 blocks, where its shadows end.", distance(256, PACK),
                "saved under a pack that reaches farther");
        assertEquals("This pack draws no shadows.", distance(64, null));
        assertEquals("Needs a shader pack.", text(CreateShadowOptions.distanceState(64, false, null)));
        assertEquals("Follow Pack", text(CreateShadowOptions.distanceText(0, PACK)));
        assertEquals("64 blocks", text(CreateShadowOptions.distanceText(64, PACK)));
    }

    @Test
    void theSliderEndsWhereThePacksShadowsDo() {
        assertEquals(192, CreateShadowOptions.most(PACK));
        PackCreateShadows uneven = new PackCreateShadows(new Casters(true, true), 105, 105);
        assertEquals(112, CreateShadowOptions.most(uneven), "the step that covers it");
        assertEquals("105 blocks", text(CreateShadowOptions.distanceText(112, uneven)));
        assertEquals("Overriding the pack: up to 105 blocks, where its shadows end.", distance(112, uneven));
        assertEquals(512, CreateShadowOptions.most(new PackCreateShadows(new Casters(true, true), 128, 1024)));
        assertEquals(512, CreateShadowOptions.most(null), "no pack to end it");
    }

    @Test
    void everythingElseThePageShowsHasAText() {
        for (CreateShadows choice : CreateShadows.values()) {
            String key = "options.chimera.createShadows." + PerformancePage.key(choice);
            assertTrue(english.has(key), key);
        }
        for (String key : List.of("options.chimera.createShadows", "options.chimera.createShadows.tooltip",
                "options.chimera.createShadows.instancing", "options.chimera.createShadowDistance",
                "options.chimera.createShadowDistance.tooltip", "options.chimera.createShadowDistance.culling",
                "options.chimera.createShadowDistance.off")) {
            assertTrue(english.has(key), key);
        }
    }

    private String shadows(CreateShadows choice, PackCreateShadows pack) {
        return text(CreateShadowOptions.shadowsState(choice, true, pack));
    }

    private String distance(int blocks, PackCreateShadows pack) {
        return text(CreateShadowOptions.distanceState(blocks, true, pack));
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
