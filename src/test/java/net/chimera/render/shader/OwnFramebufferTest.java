// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.ProgramImageBindingManifest;
import net.vulkanmod.gl.GlFramebuffer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
    void stop() throws ReflectiveOperationException {
        bind(0);
        ChimeraEntityBridge.install(null);
        ChimeraSkyBridge.endSky();
        ChimeraSkyBridge.disable();
    }

    @Test
    void theLanesServeTheWorldAlone() throws ReflectiveOperationException {
        assertTrue(ChimeraEntityBridge.routesWorldBuffers());
        bind(7);
        assertFalse(ChimeraEntityBridge.routesWorldBuffers());
        bind(0);
        assertTrue(ChimeraEntityBridge.routesWorldBuffers(), "once the mod binds the main target back");
    }

    @Test
    void theSkyAndCloudsServeTheWorldAlone() throws ReflectiveOperationException {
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
    void aModsOwnSkyKeepsItsFog() throws ReflectiveOperationException {
        ChimeraSkyBridge.beginSky();
        assertTrue(ChimeraSkyBridge.drawsUnfoggedSky("position"));
        bind(7);
        assertFalse(ChimeraSkyBridge.drawsUnfoggedSky("position"));
    }

    /** Set as VulkanMod's glBindFramebuffer sets it, which needs a device. */
    private static void bind(int framebuffer) throws ReflectiveOperationException {
        Field bound = GlFramebuffer.class.getDeclaredField("boundDrawId");
        bound.setAccessible(true);
        bound.setInt(null, framebuffer);
        assertEquals(framebuffer, GlFramebuffer.getBoundId());
    }
}
