// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel.vanilla;

import java.lang.reflect.Method;

/** Finds what other mods' mixins added to a class of the game's. */
final class OtherMixins {
    private OtherMixins() {
    }

    /**
     * Whether a mixin that is not Chimera's injects into {@code type} or a class it extends, up to {@code base}.
     * Mixin puts a $ in the name of each method it injects, and the game's own have none but in lambdas.
     */
    static boolean injectInto(Class<?> type, Class<?> base) {
        try {
            for (Class<?> each = type; each != null && each != base; each = each.getSuperclass()) {
                for (Method method : each.getDeclaredMethods()) {
                    String name = method.getName();
                    if (name.contains("$") && !name.contains("chimera$") && !name.startsWith("lambda$")) return true;
                }
            }
            return false;
        } catch (LinkageError failure) {
            // a method names a class of a mod that is not there, so not the game's
            return true;
        }
    }
}
