// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfig;
import com.seibel.distanthorizons.api.interfaces.config.IDhApiConfigValue;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderProxy;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.objects.DhApiResult;
import com.seibel.distanthorizons.core.config.Config;
import net.chimera.render.ChimeraDevice;
import net.chimera.render.PackLodInputs;
import net.chimera.render.PackLods.Showing;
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
    private boolean shaded = true;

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
        lods.start(DhApi::getApiMajorVersion);
        assertEquals(List.of("setUseDhRenderInjections[false]"), asked);
        asked.clear();
    }

    @AfterEach
    void distantHorizonsGoes() {
        ChimeraDevice.setDynamicRendering(dynamicRendering);
        PackLodInputs.leave();
        DhMod.refuse(null);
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
            case "getTrueValue" -> chosen.get(name);
            case "setValue" -> held.put(name, arguments[0]) == null;
            case "clearValue" -> held.remove(name) != null;
            default -> throw new UnsupportedOperationException(method.getName());
        });
    }

    private static FormatOnly otherEngine() {
        return new FormatOnly(EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE);
    }

    private void after(double seconds, Showing world, boolean inWorld) {
        now += (long) (seconds * 1e9);
        lods.tick(world, shaded, inWorld, now);
    }

    private void inPlace() {
        after(0, Showing.PLAIN, true);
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
        after(1, Showing.NONE, true);
        assertFalse(lods.inPlace(offered.get(0)));
        after(2, Showing.PLAIN, true);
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
        after(0.05, Showing.PLAIN, true);
        assertEquals(false, held.get(RENDERING), "given up");
    }

    @Test
    void refusedTheGameLooksAsWithoutLods() {
        after(0.05, Showing.PLAIN, true);
        answer.complete(DhApiResult.createFail("no"));
        after(0.05, Showing.PLAIN, true);
        assertEquals(false, held.get(RENDERING));
        after(0.05, Showing.PLAIN, true);
        assertEquals(1, builds(), "once");
    }

    @Test
    void aPackWithoutLodsTakesTheWorldOver() {
        inPlace();
        after(0.05, Showing.NONE, true);
        after(0.05, Showing.NONE, true);
        assertEquals(false, held.get(RENDERING));
        assertEquals(1, builds(), "what was built was not kept");
        after(5, Showing.PLAIN, true);
        assertNull(held.get(RENDERING), "the player's own again");
        assertEquals(2, builds());
        assertFalse(asked.contains("setDeferTransparentRendering[true]"));
    }

    @Test
    void aPackDrawsThemInTwoPassesAsItWantsThemBuilt() {
        inPlace();
        after(0.05, Showing.PACK, true);
        assertEquals(List.of("setDeferTransparentRendering[true]", "clearRenderDataCache"), asked);
        assertEquals(Map.of(), held, "nothing to hold off");
        assertFalse(blockModels());
        assertTrue(lods.inPlace(offered.get(0)));
        // another pack, or the same one for another dimension
        after(5, Showing.PACK, true);
        assertEquals(1, builds());
        after(5, Showing.PLAIN, true);
        assertEquals("setDeferTransparentRendering[false]", asked.get(2));
        assertEquals(2, builds());
        assertTrue(blockModels());
        // straight to a pack without them, and to one with them
        after(5, Showing.PACK, true);
        after(5, Showing.NONE, true);
        assertTrue(blockModels());
        assertFalse(lods.inPlace(offered.get(0)));
        after(0.5, Showing.PACK, true);
        assertFalse(lods.inPlace(offered.get(0)), "still held off");
        after(0.6, Showing.PACK, true);
        assertTrue(lods.inPlace(offered.get(0)));
        assertFalse(blockModels());
        after(1, Showing.PLAIN, true);
    }

    /** Whether the game shades the sides of blocks is up to the pack, and one can follow another within a tick. */
    @Test
    void anotherPacksShadingHasThemBuiltAgain() {
        inPlace();
        shaded = false;
        after(1, Showing.PACK, true);
        assertEquals(1, builds(), "for both at once");
        after(1, Showing.PACK, true);
        assertEquals(1, builds(), "another that shades alike");
        shaded = true;
        after(1, Showing.PACK, true);
        after(1, Showing.PACK, true);
        assertEquals(2, builds());
        // which lets go of the settings held for a pack
        after(1, Showing.PLAIN, true);
    }

    /** The pack loads again for each change, and until then shows what it was loaded for. */
    @Test
    void thePackFollowsThePlayersSwitch() {
        inPlace();
        assertTrue(PackLodInputs.followed());
        after(1, Showing.PACK, true);
        chosen.put(RENDERING, false);
        after(1, Showing.PACK, true);
        assertFalse(PackLodInputs.followed());
        assertEquals(Map.of(), held, "the switch is the player's to turn on again");
        assertTrue(blockModels());
        after(1, Showing.NONE, true);
        assertEquals(Map.of(), held);
        chosen.put(RENDERING, true);
        after(1, Showing.NONE, true);
        assertTrue(PackLodInputs.followed());
        assertEquals(false, held.get(RENDERING), "until the pack has loaded again");
        after(2, Showing.PACK, true);
        assertNull(held.get(RENDERING));
        ((LodEngine) offered.get(0)).owner.failed(new IllegalStateException("test"));
        after(1, Showing.PACK, true);
        assertFalse(PackLodInputs.followed());
        assertEquals(false, held.get(RENDERING));
    }

    /** Distant Horizons builds and hands over LODs all the same, which would fill the graphics memory unseen. */
    @Test
    void switchedOffNothingIsKept() {
        inPlace();
        LodEngine engine = (LodEngine) offered.get(0);
        assertFalse(engine.resting());
        chosen.put(RENDERING, false);
        asked.clear();
        after(20, Showing.PLAIN, true);
        assertFalse(engine.resting(), "the player may only be comparing");
        assertEquals(0, builds());
        after(20, Showing.PLAIN, true);
        assertTrue(engine.resting());
        assertEquals(1, builds(), "which lets go of those there are");
        after(1, Showing.PLAIN, true);
        assertEquals(1, builds());
        after(1, Showing.PACK, true);
        assertTrue(engine.resting());
        chosen.put(RENDERING, true);
        assertFalse(lods.inPlace(engine), "a frame before the next tick");
        after(1, Showing.PLAIN, true);
        assertFalse(engine.resting());
        assertTrue(lods.inPlace(engine));
        assertEquals(2, builds());
    }

    @Test
    void thePlayerHearsOfAnErrorOnce() {
        inPlace();
        assertFalse(lods.tellsOfError());
        for (int i = 0; i < 2; i++) ((LodEngine) offered.get(0)).owner.failed(new IllegalStateException("test"));
        assertTrue(lods.tellsOfError());
        assertFalse(lods.tellsOfError());
        DistantHorizons unstarted = new DistantHorizons();
        unstarted.start(() -> {
            throw new NoSuchMethodError("test");
        });
        assertTrue(unstarted.tellsOfError(), "an error before any world is kept for one");
    }

    /** The settings page says so, where chat would at every start. */
    @Test
    void anotherApiIsLeftAlone() {
        DistantHorizons other = new DistantHorizons();
        other.start(() -> DhApi.getApiMajorVersion() + 1);
        assertEquals(DhMod.Refusal.API, DhMod.refusal());
        assertEquals(List.of(), asked);
        assertFalse(other.tellsOfError());
    }

    /** Its own renderer stays off with a driver Chimera can't draw with, which would be told at every start too. */
    @Test
    void anOldDriverIsForTheSettingsPage() {
        ChimeraDevice.setDynamicRendering(false);
        after(0, Showing.PLAIN, false);
        assertEquals(DhMod.Refusal.DRIVER, DhMod.refusal());
        assertFalse(lods.tellsOfError());
        assertEquals(List.of(), offered);
        after(0, Showing.PLAIN, false);
        assertEquals(false, held.get(RENDERING));
    }

    /** The first pack loaded before Distant Horizons started, expecting it to draw. */
    @Test
    void whatAPackExpectedIsPutRight() {
        PackLodInputs.follow(null);
        new DistantHorizons().tick(Showing.PACK, true, false, now);
        assertFalse(PackLodInputs.followed(), "it never started");
        PackLodInputs.follow(null);
        chosen.put(RENDERING, false);
        after(0, Showing.PACK, false);
        assertFalse(PackLodInputs.followed(), "the player switched it off");
        DhApi.Delayed.configs = null;
        PackLodInputs.follow(null);
        DistantHorizons broken = new DistantHorizons();
        broken.start(DhApi::getApiMajorVersion);
        broken.tick(Showing.PACK, true, false, now);
        broken.tick(Showing.PACK, true, false, now);
        assertFalse(PackLodInputs.followed(), "no engine could be made");
    }

    private long builds() {
        return asked.stream().filter("clearRenderDataCache"::equals).count();
    }

    /** What Distant Horizons builds with, which its API doesn't say. */
    private static boolean blockModels() {
        return Config.Client.Advanced.Graphics.Model.enableBlockModels.get();
    }

    /** Let go of at once, Distant Horizons' quick switch would stay locked (QuickRenderToggleConfigEventHandler). */
    @Test
    void theSwitchIsHeldForAMoment() {
        inPlace();
        after(0.05, Showing.NONE, true);
        after(0.4, Showing.PLAIN, true);
        assertEquals(false, held.get(RENDERING));
        after(0.7, Showing.PLAIN, true);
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
        after(1, Showing.NONE, true);
        assertFalse(lods.cloudsHidden(), "a pack draws the world");
        after(2, Showing.PLAIN, true);
        assertTrue(lods.cloudsHidden());
        ((LodEngine) offered.get(0)).owner.failed(new IllegalStateException("test"));
        after(1, Showing.PLAIN, true);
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
        after(0.05, Showing.PLAIN, true);
        assertEquals(192, held.get(DISTANCE));
        assertEquals(List.of("clearRenderDataCache"), asked, "so that what found no room comes again");
        // still too many, some of them seconds later
        after(3, Showing.PLAIN, true);
        outOfMemory();
        after(3, Showing.PLAIN, true);
        assertEquals(192, held.get(DISTANCE));
        after(4, Showing.PLAIN, true);
        assertEquals(144, held.get(DISTANCE));
        assertEquals(2, asked.size());
        after(60, Showing.PLAIN, true);
        assertEquals(144, held.get(DISTANCE), "all fits now");
        after(1, Showing.PLAIN, false);
        assertEquals(Map.of(), held, "another world may be smaller");
    }

    @Test
    void underAPackNothingShrinks() {
        inPlace();
        outOfMemory();
        after(0.05, Showing.PLAIN, true);
        outOfMemory();
        after(1, Showing.NONE, true);
        after(60, Showing.NONE, true);
        after(1, Showing.PLAIN, true);
        assertEquals(192, held.get(DISTANCE), "all comes again after it");
    }

    @Test
    void theDistanceStaysWorthDrawing() {
        chosen.put(DISTANCE, 40);
        inPlace();
        for (int i = 0; i < 3; i++) {
            outOfMemory();
            after(20, Showing.PLAIN, true);
        }
        assertEquals(32, held.get(DISTANCE));
        assertEquals(1, asked.size());
    }
}
