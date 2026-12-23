// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

/**
 * What a load for DLSS or Frame Generation writes its own motion for, as the player set it when the pack loaded;
 * nothing until a load says.
 */
public final class ObjectMotionScope {
    private static volatile boolean entities;
    private static volatile boolean terrain;

    private ObjectMotionScope() {}

    /** Set at each pack load: mobs, items, particles, Create's moving parts and ships; swaying plants and water. */
    public static void set(boolean entities, boolean terrain) {
        ObjectMotionScope.entities = entities;
        ObjectMotionScope.terrain = terrain;
    }

    public static boolean entities() {
        return entities;
    }

    public static boolean terrain() {
        return terrain;
    }
}
