// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.chimera.testing.AppliedMixins;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Distant Horizons, VulkanMod and Chimera change some of the same game classes. Applied together by the game's own
 * Mixin library, every hook of the three finds its place.
 */
final class MixinsTogetherTest {
    private static final String DISTANT_HORIZONS = "com.seibel.distanthorizons.";
    private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";

    private static ClassNode read(String name) throws IOException {
        String file = "/" + name.replace('.', '/') + ".class";
        try (InputStream stream = MixinsTogetherTest.class.getResourceAsStream(file)) {
            ClassNode node = new ClassNode();
            new ClassReader(stream.readAllBytes()).accept(node, ClassReader.SKIP_DEBUG);
            return node;
        }
    }

    /** The mixins a mod's config names. */
    private static List<String> mixins(String config) throws IOException {
        try (InputStream stream = MixinsTogetherTest.class.getResourceAsStream("/" + config)) {
            JsonObject json = JsonParser.parseString(new String(stream.readAllBytes(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            List<String> names = new ArrayList<>();
            for (String side : List.of("mixins", "client")) {
                if (!json.has(side)) continue;
                for (JsonElement name : json.getAsJsonArray(side)) {
                    names.add(json.get("package").getAsString() + "." + name.getAsString());
                }
            }
            return names;
        }
    }

    /** The classes of the game and of Distant Horizons {@code mixin} changes. */
    private static Set<String> targets(String mixin) throws IOException {
        Set<String> targets = new LinkedHashSet<>();
        for (AnnotationNode annotation : read(mixin).invisibleAnnotations) {
            if (!annotation.desc.equals(MIXIN)) continue;
            for (int i = 0; i < annotation.values.size(); i += 2) {
                if (!(annotation.values.get(i + 1) instanceof List<?> named)) continue;
                for (Object target : named) {
                    targets.add(target instanceof Type type ? type.getClassName() : target.toString());
                }
            }
        }
        targets.removeIf(target -> !target.startsWith("net.minecraft.") && !target.startsWith(DISTANT_HORIZONS));
        return targets;
    }

    private static List<String> onto(Set<String> classes, String config) throws IOException {
        List<String> mixins = new ArrayList<>();
        for (String mixin : mixins(config)) {
            if (targets(mixin).stream().anyMatch(classes::contains)) mixins.add(mixin);
        }
        return mixins;
    }

    @Test
    void everyHookFindsItsPlace() throws Exception {
        String distantHorizons = "DistantHorizons.neoforge.mixins.json";
        Set<String> shared = new LinkedHashSet<>();
        for (String mixin : mixins(distantHorizons)) shared.addAll(targets(mixin));
        assertTrue(shared.contains("net.minecraft.client.renderer.LightTexture"));
        for (String mixin : mixins("chimera.dh.mixins.json")) shared.addAll(targets(mixin));
        // Mixin applies the mods' hooks in the order the mods load
        List<String> all = new ArrayList<>(onto(shared, distantHorizons));
        all.addAll(onto(shared, "vulkanmod.mixins.json"));
        all.addAll(onto(shared, "chimera.mixins.json"));
        all.addAll(onto(shared, "chimera.dh.mixins.json"));
        AppliedMixins applied = new AppliedMixins(all);
        Map<String, ClassNode> changed = new HashMap<>();
        for (String name : shared) {
            ClassNode node = new ClassNode();
            new ClassReader(applied.apply(name)).accept(node, 0);
            changed.put(name.substring(name.lastIndexOf('.') + 1), node);
        }
        lodsComeBeforeTerrain(changed.get("LevelRenderer"));
        terrainFadesOnceItIsDrawn(changed.get("LevelRenderer"));
        // it makes the light map's wrapper, without which it draws nothing
        assertEquals(1, calls(changed.get("LightTexture"), "updateLightTexture", "updateLightTexture").size());
        // hooks into Distant Horizons itself may miss without an error, as a later version may differ
        assertEquals(1, calls(changed.get("LightMapWrapper_neoforge"), "uploadLightmap", "chimera$skipUpload").size());
        assertEquals(1, calls(changed.get("MinecraftClientWrapper_neoforge"), "disableVanillaClouds",
                "chimera$keepOption").size());
        assertFalse(calls(changed.get("Options"), "getCloudsType", "chimera$hideClouds").isEmpty());
    }

    private static void lodsComeBeforeTerrain(ClassNode renderer) {
        List<Integer> hook = calls(renderer, "renderLevel", "chimera$drawLods");
        List<Integer> terrain = calls(renderer, "renderLevel", "renderSectionLayer");
        assertEquals(1, hook.size());
        assertTrue(hook.get(0) < terrain.get(0));
        for (int sky : calls(renderer, "renderLevel", "renderSky")) assertTrue(sky < hook.get(0));
        List<Integer> fog = calls(renderer, "renderLevel", "setupFog").stream().filter(at -> at < terrain.get(0))
                .toList();
        assertTrue(fog.get(fog.size() - 1) < hook.get(0), "after the terrain's fog");
    }

    /** The three solid layers come first; then water and tripwire, whose calls differ by the graphics setting. */
    private static void terrainFadesOnceItIsDrawn(ClassNode renderer) {
        List<Integer> layers = calls(renderer, "renderLevel", "renderSectionLayer");
        assertEquals(7, layers.size());
        List<Integer> solid = calls(renderer, "renderLevel", "chimera$fadeTerrain");
        assertEquals(1, solid.size());
        assertTrue(layers.get(2) < solid.get(0));
        assertTrue(solid.get(0) < layers.get(3));
        List<Integer> water = calls(renderer, "renderLevel", "chimera$fadeWater");
        assertEquals(2, water.size());
        for (int i = 0; i < 2; i++) {
            assertTrue(layers.get(3 + 2 * i) < water.get(i) && water.get(i) < layers.get(4 + 2 * i));
        }
    }

    /**
     * Where {@code method} calls handlers or methods whose name has {@code called} in it. Another hook may have moved
     * its body into a method named after it.
     */
    private static List<Integer> calls(ClassNode owner, String method, String called) {
        List<Integer> calls = new ArrayList<>();
        for (MethodNode node : owner.methods) {
            if (!node.name.startsWith(method)) continue;
            int at = 0;
            for (AbstractInsnNode instruction : node.instructions) {
                at++;
                if (instruction instanceof MethodInsnNode call && call.name.contains(called)) calls.add(at);
            }
        }
        return calls;
    }
}
