// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfig;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigValue;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import net.chimera.render.ChimeraDevice;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When Chimera has Distant Horizons draw, with its API played by the test. */
final class DistantHorizonsTest {
    private static final String RENDERING = "graphics.renderingEnabled";
    private static final String DISTANCE = "graphics.chunkRenderDistance";
    private static final String BOXES = "graphics.genericRendering.renderingEnabled";
    private static final String CLOUDS = "graphics.genericRendering.cloudRenderingEnabled";

    /** What the player chose, and what mods hold instead, by where the API has the setting. */
    private final Map<String, Object> chosen = new HashMap<>(Map.of(RENDERING, true, DISTANCE, 256, BOXES, true,
            CLOUDS, true));
    private final Map<String, Object> held = new HashMap<>();
    private final List<String> asked = new ArrayList<>();
    private final List<AbstractDhApiRenderDefinition> offered = new ArrayList<>();
    private CompletableFuture<DhApiResult<String>> answer;
    private final DistantHorizons lods = new DistantHorizons();
    private boolean dynamicRendering;
    private long now = System.nanoTime();

    @BeforeEach
    void distantHorizonsStarts() {
        dynamicRendering = ChimeraDevice.dynamicRendering();
        ChimeraDevice.setDynamicRendering(true);
        DhApi.Delayed.configs = settings(IDhApiConfig.class, "");
        DhApi.Delayed.renderProxy = played(IDhApiRenderProxy.class, (proxy, method, arguments) -> {
            if (method.getName().equals("setRenderDefinitionOverrideAsync")) {
                offered.add((AbstractDhApiRenderDefinition) arguments[0]);
                answer = new CompletableFuture<>();
                return answer;
            }
            asked.add(method.getName() + (arguments == null ? "" : Arrays.toString(arguments)));
            return null;
        });
        lods.start();
        assertEquals(List.of("setUseDhRenderInjections[false]"), asked);
        asked.clear();
    }

    @AfterEach
    void distantHorizonsGoes() {
        ChimeraDevice.setDynamicRendering(dynamicRendering);
        DhApi.Delayed.configs = null;
        DhApi.Delayed.renderProxy = null;
    }

    private static <T> T played(Class<T> part, InvocationHandler by) {
        return part.cast(Proxy.newProxyInstance(DistantHorizonsTest.class.getClassLoader(), new Class<?>[]{part}, by));
    }

    private <T> T settings(Class<T> group, String path) {
        return played(group, (proxy, method, arguments) -> {
            String name = path + method.getName();
            return method.getReturnType() == IDhApiConfigValue.class ? setting(name)
                    : settings(method.getReturnType(), name + ".");
        });
    }

    private IDhApiConfigValue<?> setting(String name) {
        return played(IDhApiConfigValue.class, (proxy, method, arguments) -> switch (method.getName()) {
            case "getValue" -> held.getOrDefault(name, chosen.get(name));
            case "setValue" -> held.put(name, arguments[0]) == null;
            case "clearValue" -> held.remove(name) != null;
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    private static FormatOnly otherEngine() {
        return new FormatOnly(EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE);
    }

    private void after(double seconds, boolean pack, boolean inWorld) {
        now += (long) (seconds * 1e9);
        lods.tick(pack, inWorld, now);
    }

    private void inPlace() {
        after(0, false, true);
        answer.complete(DhApiResult.createSuccess());
        assertEquals(1, offered.size());
        assertEquals(Map.of(), held);
    }

    /** VulkanMod drops the draws of Distant Horizons' own engine, and some of its set-up could fail. */
    @Test
    void anotherEngineIsNeverAskedToDraw() {
        assertFalse(lods.inPlace(otherEngine()));
        inPlace();
        assertFalse(lods.inPlace(otherEngine()));
    }

    @Test
    void itsOwnEngineIsAskedUnlessItRests() {
        inPlace();
        assertTrue(lods.inPlace(offered.get(0)));
        after(1, true, true);
        assertFalse(lods.inPlace(offered.get(0)));
        after(2, false, true);
        assertTrue(lods.inPlace(offered.get(0)));
    }

    @Test
    void lostItsPlaceTheEngineIsPutBackAFewTimes() {
        inPlace();
        for (int offers = 2; offers <= 3; offers++) {
            lods.inPlace(otherEngine());
            lods.inPlace(otherEngine());
            assertEquals(offers, offered.size(), "once until it is answered");
            answer.complete(DhApiResult.createSuccess());
        }
        lods.inPlace(otherEngine());
        assertEquals(3, offered.size());
        after(0.05, false, true);
        assertEquals(false, held.get(RENDERING), "given up");
    }

    @Test
    void refusedTheGameLooksAsWithoutLods() {
        after(0.05, false, true);
        answer.complete(DhApiResult.createFail("no"));
        after(0.05, false, true);
        assertEquals(false, held.get(RENDERING));
        after(0.05, false, true);
        assertEquals(List.of("clearRenderDataCache"), asked, "once");
    }

    @Test
    void aPackTakesTheWorldOver() {
        inPlace();
        after(0.05, true, true);
        after(0.05, true, true);
        assertEquals(false, held.get(RENDERING));
        assertEquals(List.of("clearRenderDataCache"), asked, "what was built was not kept");
        after(5, false, true);
        assertNull(held.get(RENDERING), "the player's own again");
        assertEquals(2, asked.size());
    }

    /** Let go of at once, Distant Horizons' quick switch would stay locked (QuickRenderToggleConfigEventHandler). */
    @Test
    void theSwitchIsHeldForAMoment() {
        inPlace();
        after(0.05, true, true);
        after(0.4, false, true);
        assertEquals(false, held.get(RENDERING));
        after(0.7, false, true);
        assertNull(held.get(RENDERING));
    }

    @Test
    void theGamesCloudsGiveWayOnlyToOthers() {
        assertFalse(new DistantHorizons().cloudsTaken(), "an engine of its own may turn the option off");
        inPlace();
        assertFalse(lods.cloudsHidden(), "Distant Horizons may leave the game's settings alone");
        assertTrue(lods.cloudsTaken());
        assertTrue(lods.cloudsHidden());
        for (String setting : List.of(RENDERING, BOXES, CLOUDS)) {
            chosen.put(setting, false);
            assertFalse(lods.cloudsHidden(), setting);
            chosen.put(setting, true);
        }
        after(1, true, true);
        assertFalse(lods.cloudsHidden(), "a pack draws the world");
        after(2, false, true);
        assertTrue(lods.cloudsHidden());
        ((LodEngine) offered.get(0)).owner.failed(new IllegalStateException("test"));
        after(1, false, true);
        assertFalse(lods.cloudsHidden());
    }

    private void outOfMemory() {
        ((LodEngine) offered.get(0)).owner.outOfMemory();
    }

    @Test
    void withoutRoomTheDistanceShrinksUntilAllFits() {
        inPlace();
        outOfMemory();
        assertEquals(Map.of(), held, "not in the middle of an upload");
        after(0.05, false, true);
        assertEquals(192, held.get(DISTANCE));
        assertEquals(List.of("clearRenderDataCache"), asked, "so that what found no room comes again");
        // still too many, some of them seconds later
        after(3, false, true);
        outOfMemory();
        after(3, false, true);
        assertEquals(192, held.get(DISTANCE));
        after(4, false, true);
        assertEquals(144, held.get(DISTANCE));
        assertEquals(2, asked.size());
        after(60, false, true);
        assertEquals(144, held.get(DISTANCE), "all fits now");
        after(1, false, false);
        assertEquals(Map.of(), held, "another world may be smaller");
    }

    @Test
    void underAPackNothingShrinks() {
        inPlace();
        outOfMemory();
        after(0.05, false, true);
        outOfMemory();
        after(1, true, true);
        after(60, true, true);
        after(1, false, true);
        assertEquals(192, held.get(DISTANCE), "all comes again after it");
    }

    @Test
    void theDistanceStaysWorthDrawing() {
        chosen.put(DISTANCE, 40);
        inPlace();
        for (int i = 0; i < 3; i++) {
            outOfMemory();
            after(20, false, true);
        }
        assertEquals(32, held.get(DISTANCE));
        assertEquals(1, asked.size());
    }
}
