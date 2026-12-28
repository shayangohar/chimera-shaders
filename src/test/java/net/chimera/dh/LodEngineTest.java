// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.DhApi;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiBlockMaterial;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainRenderPass;
import com.seibel.distanthorizons.api.interfaces.override.rendering.IDhApiCullingFrustum;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainContainerUniformBufferWrapper;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiMat4f;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3d;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList;
import com.seibel.distanthorizons.coreapi.DependencyInjection.OverrideInjector;
import com.seibel.distanthorizons.coreapi.interfaces.dependencyInjection.IOverrideInjector;
import net.chimera.render.PackLods;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.render.vertex.TerrainFaces;
import net.chimera.shaderpack.ShadowCullingPlan;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;

import java.awt.Color;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The engine as Distant Horizons 3.5.0's own classes see it. No Vulkan device is there, so all GPU work fails. */
final class LodEngineTest {
    private static final byte[] SOLID = Quads.compact(0, builder -> builder.addQuadUp((short) 1, (short) 2, (short) 3,
            (short) 1, 0xFF123456, (short) 0, (byte) 0, 0, (byte) 15, (byte) 0, (short) 0));
    private static final byte[] WATER = Quads.compact(0, builder -> builder.addQuadUp((short) 1, (short) 2, (short) 3,
            (short) 1, 0x80123456, (short) 0, (byte) 0, 0, (byte) 15, (byte) 0, (short) 0));

    private static final class Owner implements LodEngine.Owner {
        final List<Throwable> failures = new ArrayList<>();
        int outOfMemory;

        @Override
        public void failed(Throwable failure) {
            failures.add(failure);
        }

        @Override
        public void outOfMemory() {
            outOfMemory++;
        }
    }

    private final Owner owner = new Owner();
    private final LodPagesTest.Pretend memory = new LodPagesTest.Pretend();
    private final LodEngine engine = new LodEngine(LodDrawTest.settings(0, false), owner, memory);

    private LodBuffer uploaded(byte[] quads) {
        LodBuffer buffer = (LodBuffer) engine.createVboWrapper("terrain");
        ByteBuffer data = ByteBuffer.allocateDirect(quads.length).put(quads).flip();
        buffer.uploadVertexBuffer(data, quads.length / 8);
        return buffer;
    }

    private record Section(int x, IDhApiVertexBufferWrapper[] opaque, IDhApiVertexBufferWrapper[] seeThrough,
                           IDhApiVertexBufferWrapper[] plants) implements IDhApiTerrainBufferContainer {
        @Override
        public IDhApiVertexBufferWrapper[] getVboOpaqueWrappers() {
            return opaque;
        }

        @Override
        public IDhApiVertexBufferWrapper[] getVboTransparentWrappers() {
            return seeThrough;
        }

        @Override
        public IDhApiVertexBufferWrapper[] getVboWithoutSsaoWrappers() {
            return plants;
        }

        @Override
        public IDhApiTerrainContainerUniformBufferWrapper getUniformContainer() {
            return null;
        }

        @Override
        public byte getDetailLevel() {
            return 0;
        }

        @Override
        public int getLodPosX() {
            return x;
        }

        @Override
        public int getLodPosZ() {
            return 0;
        }

        @Override
        public DhApiVec3i getMinCornerBlockPos() {
            return new DhApiVec3i(x, -64, 0);
        }
    }

    private static <T> IDhApiReadOnlyList<T> list(List<T> of) {
        return new IDhApiReadOnlyList<>() {
            @Override
            public T get(int index) {
                return of.get(index);
            }

            @Override
            public int size() {
                return of.size();
            }
        };
    }

    @Test
    void distantHorizonsPrefersItToItsOwn() {
        assertEquals(EDhApiRenderingApi.OPEN_GL, engine.getRenderApi());
        OverrideInjector.INSTANCE.bind(AbstractDhApiRenderDefinition.class, engine);
        assertSame(engine, OverrideInjector.INSTANCE.get(AbstractDhApiRenderDefinition.class));
        assertTrue(engine.getPriority() > OverrideInjector.CORE_PRIORITY);
    }

    /** Distant Horizons calls each of these without asking whether it is there. */
    @Test
    void everyPartOfItIsThere() throws ReflectiveOperationException {
        for (Method method : AbstractDhApiRenderDefinition.class.getMethods()) {
            if (!Modifier.isAbstract(method.getModifiers())) continue;
            Object[] arguments = method.getParameterCount() == 0 ? new Object[0] : new Object[]{"name"};
            assertNotNull(method.invoke(engine, arguments), method.getName());
        }
        assertNotNull(engine.getModelTableWrapper());
    }

    @Test
    void anUploadThatFailsOnlyTellsTheOwner() {
        LodEngine broken = new LodEngine(LodDrawTest.settings(0, false), owner);
        IDhApiVertexBufferWrapper buffer = broken.createVboWrapper("terrain");
        buffer.uploadVertexBuffer(ByteBuffer.allocateDirect(SOLID.length).put(SOLID).flip(), 4);
        assertEquals(1, owner.failures.size());
        assertEquals(0, buffer.getVertexCount());
        buffer.close();
    }

    /** An exception in a pass would have Distant Horizons switch its rendering off. */
    @Test
    void aPassThatFailsOnlyTellsTheOwner() throws ReflectiveOperationException {
        List<Object> parts = new ArrayList<>(List.of(engine.getMetaRenderer(), engine.getTerrainRenderer(),
                engine.getFogRenderer(), engine.getSsaoRenderer(), engine.getFarFadeRenderer(),
                engine.getAntiAliasRenderer(), engine.getDebugWireframeRenderer(), engine.getVanillaFadeRenderer(),
                engine.getTestTriangleRenderer(), engine.getGenericRenderer(), engine.getTextureAtlasWrapper(),
                engine.getModelTableWrapper()));
        for (Object part : parts) {
            for (Class<?> api : part.getClass().getInterfaces()) {
                for (Method method : api.getDeclaredMethods()) {
                    Object[] arguments = new Object[method.getParameterCount()];
                    for (int i = 0; i < arguments.length; i++) {
                        arguments[i] = method.getParameterTypes()[i] == int.class ? 16 : null;
                    }
                    try {
                        api.getMethod(method.getName(), method.getParameterTypes()).invoke(part, arguments);
                    } catch (InvocationTargetException thrown) {
                        throw new AssertionError(api.getSimpleName() + "." + method.getName(), thrown.getCause());
                    }
                }
            }
        }
        assertFalse(owner.failures.isEmpty());
    }

    @Test
    void sectionsAreGatheredByWhatTheyNeed() {
        Section near = new Section(100, new IDhApiVertexBufferWrapper[]{uploaded(SOLID), uploaded(SOLID)},
                new IDhApiVertexBufferWrapper[]{uploaded(WATER)}, new IDhApiVertexBufferWrapper[]{uploaded(SOLID)});
        // a buffer can be missing while its section is closed
        Section far = new Section(300, new IDhApiVertexBufferWrapper[]{null, uploaded(SOLID)},
                new IDhApiVertexBufferWrapper[0], new IDhApiVertexBufferWrapper[0]);
        engine.frame.begin(new DhApiRenderParam(), new Vec3(40, 0, 0));
        for (EDhApiTerrainRenderPass part : EDhApiTerrainRenderPass.values()) {
            engine.getTerrainRenderer().render(null, part, list(List.of(near, far)));
        }
        assertEquals(List.of(), owner.failures);
        assertEquals(4, engine.frame.solid.count());
        assertEquals(1, engine.frame.water.count());
        // one place for each section and pass that draws something
        ByteBuffer places = ByteBuffer.allocateDirect(engine.frame.originBytes())
                .order(ByteOrder.nativeOrder());
        engine.frame.writeOrigins(MemoryUtil.memAddress(places));
        assertEquals(4 * LodFrame.ORIGIN_BYTES, places.capacity());
        Set<Float> across = new TreeSet<>();
        for (int i = 0; i < 4; i++) across.add(places.getFloat(i * LodFrame.ORIGIN_BYTES));
        assertEquals(Set.of(60F, 260F), across);
        assertEquals(-64F, places.getFloat(4));
    }

    /** Distant Horizons asks for it each frame that the player has it on, whoever draws the world. */
    @Test
    void onlyLodsWithoutAPackAreSmoothed() {
        for (PackLods.Showing showing : PackLods.Showing.values()) {
            engine.show(showing);
            engine.frame.begin(new DhApiRenderParam(), Vec3.ZERO);
            assertFalse(engine.frame.smooth, "not asked for");
            engine.getAntiAliasRenderer().render(null);
            assertEquals(showing == PackLods.Showing.PLAIN, engine.frame.smooth, showing.name());
        }
    }

    /** Distant Horizons draws grass after the ambient occlusion, which a pack doesn't want. */
    @Test
    void whatComesAfterTheOcclusionStaysOutOfIt() {
        IDhApiVertexBufferWrapper[] some = {uploaded(SOLID)};
        Section section = new Section(100, some, new IDhApiVertexBufferWrapper[0], some);
        for (PackLods.Showing showing : new PackLods.Showing[]{PackLods.Showing.PLAIN, PackLods.Showing.PACK}) {
            engine.show(showing);
            engine.frame.begin(new DhApiRenderParam(), Vec3.ZERO);
            engine.getSsaoRenderer().render(null);
            assertFalse(engine.frame.occluded(), "nothing to darken");
            engine.frame.begin(new DhApiRenderParam(), Vec3.ZERO);
            engine.getTerrainRenderer().render(null, EDhApiTerrainRenderPass.OPAQUE, list(List.of(section)));
            engine.getSsaoRenderer().render(null);
            engine.getTerrainRenderer().render(null, EDhApiTerrainRenderPass.OPAQUE_WITHOUT_SSAO,
                    list(List.of(section)));
            boolean plain = showing == PackLods.Showing.PLAIN;
            assertEquals(plain, engine.frame.occluded());
            assertEquals(plain ? 1 : 2, engine.frame.solid.count());
            assertEquals(plain ? 1 : 0, engine.frame.lateSolid.count());
            engine.frame.end();
            assertTrue(engine.frame.empty());
        }
        assertEquals(List.of(), owner.failures);
    }

    /**
     * One question to Distant Horizons serves the view and the shadow map: each gets the sections it needs, water for
     * the map included, and later the view's own water.
     */
    @Test
    void whatCastsShadowsComesWithWhatIsSeen() {
        IDhApiCullingFrustum own = new IDhApiCullingFrustum() {
            @Override
            public void update(int bottom, int top, DhApiMat4f clip) {
            }

            @Override
            public boolean intersects(int x, int z, int width, int detail) {
                return x >= 0;
            }

            @Override
            public int getPriority() {
                return IOverrideInjector.MIN_NON_CORE_OVERRIDE_PRIORITY;
            }
        };
        DhApi.overrides.bind(IDhApiCullingFrustum.class, own);
        List<Section> sections = new ArrayList<>();
        for (int x : new int[] {0, 1024, -128}) {
            sections.add(new Section(x, new IDhApiVertexBufferWrapper[]{uploaded(SOLID)},
                    new IDhApiVertexBufferWrapper[]{uploaded(WATER)}, new IDhApiVertexBufferWrapper[0]));
        }
        Vec3 camera = new Vec3(8, 70, 8);
        try {
            // casters up to 200 blocks around the camera
            engine.gather(() -> {
                IDhApiCullingFrustum asked = DhApi.overrides.get(IDhApiCullingFrustum.class);
                asked.update(-64, 256, null);
                assertTrue(asked.intersects(0, 0, 64, 6), "both");
                assertTrue(asked.intersects(1024, 0, 64, 6), "seen alone");
                assertTrue(asked.intersects(-128, 0, 64, 6), "casts alone");
                assertFalse(asked.intersects(-1024, 0, 64, 6), "neither");
                engine.frame.begin(new DhApiRenderParam(), camera);
                engine.getTerrainRenderer().render(null, EDhApiTerrainRenderPass.OPAQUE, list(sections));
                engine.getMetaRenderer().runRenderPassCleanup(null);
            }, new ShadowCullingFrustum(new ShadowCullingPlan.Culler(ShadowCullingPlan.Mode.DISTANCE, 200, 0),
                    new Matrix4f(), new Vector3f(0, 1, 0)), TerrainFaces.ALL, camera,
                    LevelHeightAccessor.create(-64, 384));
            assertEquals(List.of(2, 2, 2, 0), counts(), "kept for later");
            engine.frame.begin(new DhApiRenderParam(), camera);
            engine.getTerrainRenderer().render(null, EDhApiTerrainRenderPass.TRANSPARENT, list(sections));
            assertEquals(List.of(0, 0, 0, 2), counts());
            engine.gatherNone();
            assertSame(own, DhApi.overrides.get(IDhApiCullingFrustum.class));
            engine.getTerrainRenderer().render(null, EDhApiTerrainRenderPass.OPAQUE, list(sections));
            assertEquals(List.of(3, 0, 0, 2), counts(), "whatever Distant Horizons gives is seen again");
            assertEquals(List.of(), owner.failures);
        } finally {
            DhApi.overrides.unbind(IDhApiCullingFrustum.class, own);
        }
    }

    private List<Integer> counts() {
        return Stream.of(engine.frame.solid, engine.frame.casters, engine.frame.waterCasters, engine.frame.water)
                .map(LodDraws::count).toList();
    }

    /** Clouds as Distant Horizons draws them each frame: a group that holds one buffer, and builds when told to. */
    private final class Clouds {
        final LodBoxBuffer boxes = (LodBoxBuffer) engine.createGenericObjectVboContainer();
        int builds;
        final IDhApiRenderableBoxGroup group = (IDhApiRenderableBoxGroup) Proxy.newProxyInstance(
                LodEngineTest.class.getClassLoader(), new Class<?>[]{IDhApiRenderableBoxGroup.class},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "getRenderVertexBufferContainer" -> boxes;
                    case "getOriginBlockPos" -> new DhApiVec3d();
                    case "getSkyLight", "getBlockLight" -> 15;
                    case "getShading" -> null;
                    case "triggerBoxChange" -> {
                        builds++;
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });

        void build() {
            boxes.updateCpuSideVertexData(List.of(new DhApiRenderableBox(new DhApiVec3d(), new DhApiVec3d(1, 1, 1),
                    Color.WHITE, EDhApiBlockMaterial.UNKNOWN)));
            boxes.uploadDataToGpu();
        }

        int draw() {
            engine.frame.begin(new DhApiRenderParam(), Vec3.ZERO);
            engine.getGenericRenderer().render(null, group);
            return engine.frame.boxes.count();
        }
    }

    /** Distant Horizons never closes a group's buffers, and builds a group's boxes only when they change. */
    @Test
    void unusedBoxesAreGivenBackAndBuiltAgain() {
        Clouds clouds = new Clouds();
        clouds.build();
        assertEquals(1, clouds.draw());
        // behind the camera for a while
        for (int tick = 0; tick < LodEngine.KEPT_TICKS - 1; tick++) engine.tick(false);
        assertEquals(1, clouds.draw());
        // a shader pack draws the world, or there is none
        engine.tick(true);
        memory.finishFrames();
        engine.tick(true);
        assertEquals(1, memory.destroyed.size(), "their page is free too");
        assertEquals(0, clouds.draw() + clouds.draw());
        assertEquals(1, clouds.builds, "asked for once");
        clouds.build();
        assertEquals(1, clouds.draw());
        // the level was left for another
        for (int tick = 0; tick <= LodEngine.KEPT_TICKS; tick++) engine.tick(false);
        assertEquals(0, clouds.draw());
        assertEquals(2, clouds.builds);
        assertEquals(List.of(), owner.failures);
    }

    @Test
    void boxesWithoutRoomAreTriedAgainLater() {
        memory.room = 0;
        Clouds clouds = new Clouds();
        clouds.build();
        for (int tick = 0; tick < 100; tick++) {
            assertEquals(0, clouds.draw());
            engine.tick(false);
        }
        assertEquals(0, clouds.builds, "not each frame");
        memory.room = 1;
        for (int tick = 0; tick < 200; tick++) engine.tick(false);
        clouds.draw();
        assertEquals(1, clouds.builds);
        clouds.build();
        assertEquals(1, clouds.draw());
    }

    @Test
    void waterIsKnownByItsColour() {
        assertEquals(LodPages.Kind.SOLID, uploaded(SOLID).range().page.kind);
        assertEquals(LodPages.Kind.WATER, uploaded(WATER).range().page.kind);
    }

    @Test
    void aClosedBufferTakesNothingMore() {
        LodBuffer buffer = uploaded(SOLID);
        assertEquals(4, buffer.getVertexCount());
        buffer.close();
        buffer.uploadVertexBuffer(ByteBuffer.allocateDirect(SOLID.length).put(SOLID).flip(), 4);
        assertEquals(0, buffer.getVertexCount());
        memory.finishFrames();
        engine.tick(true);
        assertEquals(1, memory.destroyed.size(), "nothing holds on to the page");
    }

    @Test
    void whatHasNoRoomIsReported() {
        memory.room = 0;
        assertEquals(0, uploaded(SOLID).getVertexCount());
        assertEquals(1, owner.outOfMemory);
        assertEquals(List.of(), owner.failures);
    }

    @Test
    void atRestNothingIsKept() {
        engine.show(PackLods.Showing.NONE);
        assertEquals(0, uploaded(SOLID).getVertexCount());
        engine.getTextureAtlasWrapper().tryCreateOrResize(4096, 256);
        assertEquals(0, memory.made + owner.outOfMemory + owner.failures.size());
    }
}
