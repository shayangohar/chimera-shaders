// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexFormat;
import java.io.IOException;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.chimera.shaderpack.MixinBytecode;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.ProgramImageBindingManifest;
import net.vulkanmod.gl.GlFramebuffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.tree.MethodInsnNode;

/**
 * What a mod draws into a framebuffer of its own is the game's, as in Iris. The pack's windows would put it in the
 * world, as with the second sky Ars Nouveau draws each frame for its own texture.
 */
final class OwnFramebufferTest {
    private static final PackPipelines.PackSky SKY = new PackPipelines.PackSky(null, new int[0], "", "",
            DefaultVertexFormat.POSITION, null, new ProgramImageBindingManifest(List.of()));

    @BeforeEach
    void drawWithAPack() {
        ChimeraEntityBridge.install(new InstalledLanes(null, null, null, null, null, null, null, null, null, null,
                new PackPipelines.PackHand(Map.of()), null, null, null, Map.of(), null, null, null, null, true, true,
                false));
        ChimeraEntityBridge.setEnabled(true);
        ChimeraEntityBridge.beginWorldWindow();
    }

    @AfterEach
    void stop() {
        bind(0);
        ChimeraEntityBridge.install(null);
        ChimeraSkyBridge.endSky();
        ChimeraSkyBridge.disable();
    }

    @Test
    void theLanesServeTheWorldAlone() {
        assertTrue(ChimeraEntityBridge.routesWorldBuffers());
        bind(7);
        assertFalse(ChimeraEntityBridge.routesWorldBuffers());
        bind(0);
        assertTrue(ChimeraEntityBridge.routesWorldBuffers(), "once the mod binds the main target back");
        bind(-1);
        assertTrue(ChimeraEntityBridge.routesWorldBuffers(), "by its number too, as Lodestone does each frame");
    }

    @Test
    void theSkyAndCloudsServeTheWorldAlone() {
        ChimeraSkyBridge.install(new PackPipelines.PackSkyFamily(Map.of(DefaultVertexFormat.POSITION, SKY)), null,
                null, true, null);
        ChimeraSkyBridge.setEnabled(true);
        ChimeraSkyBridge.beginSky();
        assertSame(SKY, ChimeraSkyBridge.programFor("position", DefaultVertexFormat.POSITION));
        assertTrue(ChimeraSkyBridge.skipHostClouds());
        bind(7);
        assertNull(ChimeraSkyBridge.programFor("position", DefaultVertexFormat.POSITION));
        assertFalse(ChimeraSkyBridge.skipHostClouds(), "the mod gets the game's clouds");
    }

    /** A pack without gbuffers_skybasic takes the fog off the world's sky, as Iris's program for it does. */
    @Test
    void aModsOwnSkyKeepsItsFog() {
        ChimeraSkyBridge.beginSky();
        assertTrue(ChimeraSkyBridge.drawsUnfoggedSky("position"));
        bind(7);
        assertFalse(ChimeraSkyBridge.drawsUnfoggedSky("position"));
    }

    /** The lane was picked for the world, and only then does the type's output state bind the mod's framebuffer. */
    @Test
    void aLanesBatchDrawsToTheWorldWhateverItsTypeBinds() throws IOException {
        ChimeraEntityBridge.setUp(() -> bind(7));
        assertEquals(0, GlFramebuffer.getBoundId());
        // the types themselves need the game's registries
        for (String type : List.of("FamilyRenderType", "HeldLaneRenderType")) {
            assertTrue(MixinBytecode.nativeClass("net/chimera/render/shader/" + type).methods.stream()
                    .flatMap(method -> Arrays.stream(method.instructions.toArray()))
                    .anyMatch(instruction -> instruction instanceof MethodInsnNode call
                            && call.name.equals("setUp")), type);
        }
    }

    /** The game draws glow outlines in a framebuffer of their own, in the world alone, so no lane may take them. */
    @Test
    void noLaneTakesAGlowOutline() {
        String shader = "rendertype_outline";
        VertexFormat format = DefaultVertexFormat.POSITION_TEX_COLOR;
        for (ChimeraEntityBridge.Family context : Arrays.asList(ChimeraEntityBridge.Family.ENTITY,
                ChimeraEntityBridge.Family.BLOCK, null)) {
            assertNull(IrisShaderKeys.worldFamily(shader, format, context));
            assertNull(IrisShaderKeys.shadowFamily(shader, format, context));
        }
        for (HostLayoutLane.Pass pass : HostLayoutLane.Pass.values()) {
            assertNull(HostLayoutLane.forDraw(shader, format, pass));
        }
    }

    /** Set as VulkanMod's glBindFramebuffer sets it, which needs a device. */
    private static void bind(int framebuffer) {
        try {
            Field bound = GlFramebuffer.class.getDeclaredField("boundDrawId");
            bound.setAccessible(true);
            bound.setInt(null, framebuffer);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
        assertEquals(framebuffer, GlFramebuffer.getBoundId());
    }
}
