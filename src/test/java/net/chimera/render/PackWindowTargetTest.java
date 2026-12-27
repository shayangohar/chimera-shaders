// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import org.junit.jupiter.api.Test;

/** A pack's window opens where the pass draws, and leaves alone a framebuffer a mod binds while it is open. */
final class PackWindowTargetTest {
    @Test
    void aWindowOpensForTheCurrentTargetAndTheShadowMapAlone() throws ReflectiveOperationException {
        ChimeraMainPass pass = passWithoutADevice();
        Framebuffer world = new Bare();
        Framebuffer shadow = new Bare();
        pass.currentFramebuffer = world;
        PackShadowPass shadows = new PackShadowPass(pass);
        set(ChimeraShadowMap.class, "shadowFramebuffer", shadows.shadowMap, shadow);
        set(ChimeraMainPass.class, "shadowPass", pass, shadows);
        assertTrue(pass.opensWindows(world));
        assertTrue(pass.opensWindows(shadow));
        assertFalse(pass.opensWindows(new Bare()), "a mod's");
        pass.currentFramebuffer = new Bare();
        assertFalse(pass.opensWindows(world), "no longer the one drawn to");
    }

    private static final class Bare extends Framebuffer {
    }

    /** One with no field set, since its constructor makes images. */
    private static ChimeraMainPass passWithoutADevice() throws ReflectiveOperationException {
        // javac warns of the type itself
        Class<?> unsafe = Class.forName("sun.misc.Unsafe");
        Field instance = unsafe.getDeclaredField("theUnsafe");
        instance.setAccessible(true);
        return (ChimeraMainPass) unsafe.getMethod("allocateInstance", Class.class)
                .invoke(instance.get(null), ChimeraMainPass.class);
    }

    private static void set(Class<?> owner, String name, Object target, Object value)
            throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
