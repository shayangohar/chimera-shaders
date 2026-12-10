// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.lib.backend.SimpleBackend;
import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/**
 * Chimera's Flywheel backend, {@code chimera:instancing}: Create's moving parts drawn as instances on Vulkan. Only
 * loaded when Flywheel is installed.
 */
public final class FlywheelBackend {
    /**
     * Below Flywheel's own indirect backend (1000), which never runs on VulkanMod: Flywheel falls back downwards
     * from the backend its config names, so a higher priority would be skipped. Above VulkanMod's stub (750).
     */
    private static final int PRIORITY = 900;
    /** Nothing draws an engine's frames yet, so the backend is never on offer. */
    private static final boolean DRAWS = false;
    private static volatile boolean demoted;

    private FlywheelBackend() {
    }

    /** Offers the backend to Flywheel, which chooses it while {@link #supported} holds. */
    public static void register() {
        SimpleBackend.builder()
                .engineFactory(level -> {
                    throw new UnsupportedOperationException("chimera:instancing has no drawer");
                })
                .priority(PRIORITY)
                .supported(FlywheelBackend::supported)
                .register(ResourceLocation.fromNamespaceAndPath(ChimeraMod.MOD_ID, "instancing"));
    }

    /** Flywheel asks on every level renderer reload; false leaves it on its own backends, which here means off. */
    static boolean supported() {
        return supported(DRAWS, ChimeraConfig.get().flywheelInstancing(), demoted);
    }

    static boolean supported(boolean draws, boolean switchedOn, boolean demoted) {
        return draws && switchedOn && !demoted;
    }

    /** Stops instancing after a failure, says why once, and hands Create's drawing back to Flywheel. */
    static void demote(String what, Throwable cause) {
        if (demoted) return;
        demoted = true;
        ChimeraMod.LOGGER.error("[chimera] Flywheel instancing stopped: {}. Create draws without it until the"
                + " switch is turned off and on again", what, cause);
        reloadLevel(true);
    }

    /** The settings switch changed: a failure is forgiven and Flywheel chooses its backend again. */
    public static void switched() {
        demoted = false;
        reloadLevel(false);
    }

    /** Reloads the level renderer before the next frame, which makes Flywheel choose its backend again. */
    private static void reloadLevel(boolean tell) {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.tell(() -> {
            if (minecraft.level == null) return;
            minecraft.levelRenderer.allChanged();
            if (tell) minecraft.gui.getChat().addMessage(Component.translatable("chimera.flywheel.stopped"));
        });
    }
}
