// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.config;

/** What writes its own motion for DLSS: nothing, mobs, items, particles and ships, or plants and water as well. */
public enum ObjectMotion {
    OFF, ENTITIES, ALL;

    /** Whether mobs, items, particles, Create's moving parts and ships write theirs. */
    public boolean entities() {
        return this != OFF;
    }

    /** Whether swaying plants and water write theirs. */
    public boolean terrain() {
        return this == ALL;
    }
}
