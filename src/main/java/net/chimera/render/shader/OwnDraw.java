// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.mojang.blaze3d.vertex.MeshData;
import net.minecraft.client.renderer.RenderType;

/**
 * Render types that override draw. CodeChickenLib's draws a stored model, and batches an empty triangle only to be
 * called. One that wraps another type may draw its batch after all, but is not told apart.
 */
final class OwnDraw {
    private static final ClassValue<Boolean> OVERRIDES = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("draw", MeshData.class).getDeclaringClass() != RenderType.class;
            } catch (NoSuchMethodException | LinkageError unreadable) {
                // another method may name a class of a mod that isn't there
                return false;
            }
        }
    };

    private OwnDraw() {}

    static boolean has(Class<? extends RenderType> type) {
        return OVERRIDES.get(type);
    }
}
