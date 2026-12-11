// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.render.shader;

/**
 * The instanced draws a shader pack's later passes make room for. The Flywheel backend draws its opaque instances
 * from Flywheel's own hook; its translucent ones and its shadow casters wait for these.
 */
public final class InstancedPasses {
    /** Draws what its last opaque pass left for these passes. */
    public interface Drawer {
        /** After translucent terrain. */
        void drawTranslucent();

        /**
         * Among the shadow pass's casters, with the light's matrices set: the opaque instances of what entities
         * draw when the pack casts {@code entities}, and of what block entities draw when it casts
         * {@code blockEntities}.
         */
        void drawShadowCasters(boolean entities, boolean blockEntities);

        /** The see-through rest, after the pre-translucent shadow copy, so packs tint the light through them. */
        void drawSeeThroughShadowCasters();
    }

    private static Drawer drawer;

    private InstancedPasses() {}

    public static void set(Drawer next) {
        drawer = next;
    }

    /** Forgets {@code gone} if it is the one set. */
    public static void clear(Drawer gone) {
        if (drawer == gone) drawer = null;
    }

    public static void drawTranslucent() {
        if (drawer != null) drawer.drawTranslucent();
    }

    public static void drawShadowCasters(boolean entities, boolean blockEntities) {
        if (drawer != null) drawer.drawShadowCasters(entities, blockEntities);
    }

    public static void drawSeeThroughShadowCasters() {
        if (drawer != null) drawer.drawSeeThroughShadowCasters();
    }
}
