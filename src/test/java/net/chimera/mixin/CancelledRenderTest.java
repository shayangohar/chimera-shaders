// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.mixin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraEntityBridge.Family;
import net.chimera.render.shader.FamilyBufferSource;
import net.chimera.testing.AppliedMixins;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** What a hook opens around a draw is closed when another mod cancels the draw, or it throws. */
public final class CancelledRenderTest {
    /** How often CullBlockEntityMixin has stepped in. */
    public static int cancelled;
    private static AppliedMixins mixins;

    @BeforeAll
    static void apply() throws ReflectiveOperationException {
        // a mod loaded after Chimera hooks the head after it
        mixins = new AppliedMixins(List.of("net.chimera.mixin.ChimeraBlockEntityRenderDispatcherMixin",
                "net.chimera.mixin.ChimeraBannerRendererMixin", "net.chimera.testing.hooks.CullBlockEntityMixin"));
    }

    @Test
    void anEntityAfterACulledBlockEntityIsNoBlockEntity() throws Exception {
        Class<?> type = mixins.load("net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher");
        Object dispatcher = type.getConstructors()[0].newInstance(null, null, null, null, null);
        method(type, "render").invoke(dispatcher, new Chest(), 0.0F, null, null);
        assertEquals(1, cancelled, "the other mod cancelled the draw");
        assertEquals(Family.ENTITY,
                ChimeraEntityBridge.worldTypeFamily("rendertype_entity_cutout", DefaultVertexFormat.NEW_ENTITY));
    }

    @Test
    void aBannerThatThrowsClosesItsGroup() throws Exception {
        Method patterns = method(mixins.load("net.minecraft.client.renderer.blockentity.BannerRenderer"),
                "renderPatterns");
        Object[] nothing = {null, null, 0, 0, null, null, true, null, null, false};
        assertThrows(InvocationTargetException.class, () -> patterns.invoke(null, nothing));
        assertTrue(FamilyBufferSource.startLevelGroup(), "no group is left open");
        FamilyBufferSource.endLevelGroup();
    }

    /** The longest of the overloads, which the others call. */
    private static Method method(Class<?> type, String name) {
        return Arrays.stream(type.getMethods()).filter(method -> method.getName().equals(name))
                .max((one, other) -> one.getParameterCount() - other.getParameterCount()).orElseThrow();
    }

    /** One no registry has to know. */
    private static final class Chest extends BlockEntity {
        Chest() {
            super(null, BlockPos.ZERO, null);
        }

        @Override
        public boolean isValidBlockState(BlockState state) {
            return true;
        }
    }
}
