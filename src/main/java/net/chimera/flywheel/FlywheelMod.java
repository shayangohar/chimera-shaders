// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import net.neoforged.fml.ModList;

/** Whether Flywheel is installed; the one class of this package that is safe to load without it. */
public final class FlywheelMod {
    private static final String ID = "flywheel";

    private FlywheelMod() {
    }

    public static boolean installed() {
        ModList mods = ModList.get();
        return mods != null && mods.isLoaded(ID);
    }
}
