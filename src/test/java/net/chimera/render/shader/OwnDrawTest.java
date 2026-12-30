// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.RenderType;
import org.junit.jupiter.api.Test;

/** Draconic Evolution's tools were invisible in the hand, as a pack's lane drew their empty batch alone. */
final class OwnDrawTest {
    private abstract static class Plain extends RenderType {
        private Plain() {
            super("", null, null, 0, false, false, null, null);
        }

        /** CodeChickenLib has one of these too. */
        public void draw(Runnable model) {}
    }

    private abstract static class StoredModel extends Plain {
        @Override
        public void draw(MeshData placeholder) {}
    }

    private abstract static class WithCallback extends StoredModel {}

    @Test
    void onlyATypeThatOverridesDrawHasItsOwn() throws ClassNotFoundException {
        assertFalse(OwnDraw.has(RenderType.class));
        assertFalse(OwnDraw.has(vanillaType()));
        assertFalse(OwnDraw.has(Plain.class));
        assertTrue(OwnDraw.has(StoredModel.class));
        assertTrue(OwnDraw.has(WithCallback.class), "inherited");
    }

    /** What every vanilla type is, and most mods' types. */
    private static Class<? extends RenderType> vanillaType() throws ClassNotFoundException {
        return Class.forName(RenderType.class.getName() + "$CompositeRenderType", false,
                RenderType.class.getClassLoader()).asSubclass(RenderType.class);
    }
}
