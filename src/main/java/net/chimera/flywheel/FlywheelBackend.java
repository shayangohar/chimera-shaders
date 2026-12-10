// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.lib.backend.SimpleBackend;
import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.render.ChimeraRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Chimera's Flywheel backend, {@code chimera:instancing}: Create's moving parts drawn as instances on Vulkan. Only
 * loaded when Flywheel is installed.
 */
public final class FlywheelBackend {
    /**
     * Flywheel starts from the backend its config names, by default the highest priority, and falls back only to
     * lower ones. 900 is reached from the default and from {@code flywheel:indirect} (1000), which never runs on
     * VulkanMod, and comes before VulkanMod's own backend (750).
     */
    private static final int PRIORITY = 900;
    private static volatile boolean demoted;
    /** Client ticks while the game runs, the clock of the shaders' animations; the level renderer counts the same. */
    private static int ticks;

    private FlywheelBackend() {
    }

    /** Offers the backend to Flywheel, which chooses it while {@link #supported} holds. */
    public static void register() {
        SimpleBackend.builder()
                .engineFactory(level -> new FlywheelEngine(new VulkanDrawer(() -> ticks), FlywheelBackend::demote))
                .priority(PRIORITY)
                .supported(FlywheelBackend::supported)
                .register(ResourceLocation.fromNamespaceAndPath(ChimeraMod.MOD_ID, "instancing"));
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> {
            if (!Minecraft.getInstance().isPaused()) ticks++;
        });
    }

    /** Pipelines hold shaders read from the game's resources, so a reload of those drops them. */
    public static ResourceManagerReloadListener reloadListener() {
        return manager -> Programs.clear();
    }

    /**
     * Flywheel asks on every level renderer reload. False leaves it to the backends below this one: off, unless
     * VulkanMod's experimental one is enabled. Instances are not drawn under a shader pack yet.
     */
    static boolean supported() {
        return ChimeraConfig.get().flywheelInstancing() && !demoted && !packLoaded();
    }

    static boolean packLoaded() {
        return ChimeraRenderer.loadedPack() != null;
    }

    /** Stops instancing after a failed draw, says so once, and hands Create's drawing back to Flywheel. */
    static void demote(RuntimeException cause) {
        if (demoted) return;
        demoted = true;
        ChimeraMod.LOGGER.error("[chimera] Flywheel instancing stopped after a failed draw. Create draws without"
                + " it until the switch is turned off and on again", cause);
        reloadLevel(true);
    }

    /** The settings switch changed: a failure is forgiven and Flywheel chooses its backend again. */
    public static void switched() {
        demoted = false;
        reloadLevel(false);
    }

    /** Reloads the level renderer before the next frame, which makes Flywheel choose its backend again. */
    static void reloadLevel(boolean tell) {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.tell(() -> {
            if (minecraft.level == null) return;
            minecraft.levelRenderer.allChanged();
            if (tell) minecraft.gui.getChat().addMessage(Component.translatable("chimera.flywheel.stopped"));
        });
    }
}
