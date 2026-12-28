// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
import net.chimera.testing.AppliedMixins;
import net.vulkanmod.compat.render.RenderStateSnapshot;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import sun.misc.Unsafe;

/** A state the interface left is still restored once, by both of VulkanMod's keepers. */
final class DeferredDrawStateTest {
    @ParameterizedTest
    @ValueSource(strings = {"GuiEntityRenderState", "GuiItemRenderState"})
    void aStateIsGoneOnceRestored(String keeper) throws Exception {
        Class<?> type = Applied.MIXINS.load("net.vulkanmod.compat.render." + keeper);
        Field state = type.getDeclaredField("DEFERRED_DRAW_STATE");
        state.setAccessible(true);
        @SuppressWarnings("unchecked")
        ThreadLocal<Object> kept = (ThreadLocal<Object>) state.get(null);
        assertEquals(List.of(false, true, false, false), List.of(held(type), held(type, kept), held(type), held(type)));
    }

    /** Whether a state is held, after another batch's end. */
    private static boolean held(Class<?> type) throws ReflectiveOperationException {
        try {
            type.getMethod("restoreDeferredDrawState").invoke(null);
        } catch (InvocationTargetException empty) {
            // an empty snapshot holds nothing to restore, and is dropped before it is asked to
        }
        return (boolean) type.getMethod("hasDeferredDrawState").invoke(null);
    }

    /** The same once the interface has left one. */
    private static boolean held(Class<?> type, ThreadLocal<Object> kept) throws ReflectiveOperationException {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        kept.set(((Unsafe) field.get(null)).allocateInstance(RenderStateSnapshot.class));
        return (boolean) type.getMethod("hasDeferredDrawState").invoke(null);
    }

    /** One a JVM. */
    private static final class Applied {
        static final AppliedMixins MIXINS;

        static {
            try {
                MIXINS = new AppliedMixins(List.of("net.chimera.mixin.ChimeraDeferredDrawStateMixin"));
            } catch (ReflectiveOperationException failure) {
                throw new ExceptionInInitializerError(failure);
            }
        }
    }
}
