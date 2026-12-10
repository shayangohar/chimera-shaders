// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import dev.engine_room.flywheel.lib.backend.SimpleBackend;
import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.render.ChimeraRenderer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.chunk.LevelChunk;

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

    private FlywheelBackend() {
    }

    /** Offers the backend to Flywheel, which chooses it while {@link #supported} holds. */
    public static void register() {
        SimpleBackend.builder()
                .engineFactory(level -> {
                    offerLoadedBlockEntities(level);
                    return new FlywheelEngine(new VulkanDrawer(), LightSections.of(level), FlywheelBackend::demote);
                })
                .priority(PRIORITY)
                .supported(FlywheelBackend::supported)
                .register(ResourceLocation.fromNamespaceAndPath(ChimeraMod.MOD_ID, "instancing"));
    }

    /**
     * Flywheel gives a block entity its visual when vanilla compiles the block's section, which VulkanMod does
     * itself, and every level renderer reload starts a new engine with none; so each loaded block entity is offered
     * again once the engine stands. Flywheel ignores one it already has or cannot draw; a Ponder scene adds its own.
     */
    private static void offerLoadedBlockEntities(LevelAccessor level) {
        Minecraft minecraft = Minecraft.getInstance();
        if (level != minecraft.level) return;
        minecraft.tell(() -> {
            VisualizationManager manager = VisualizationManager.get(level);
            ClientLevel client = minecraft.level;
            if (manager == null || client != level || minecraft.player == null) return;
            ChunkPos centre = minecraft.player.chunkPosition();
            // the client keeps chunks a few past the render distance
            int radius = minecraft.options.getEffectiveRenderDistance() + 3;
            for (int x = centre.x - radius; x <= centre.x + radius; x++) {
                for (int z = centre.z - radius; z <= centre.z + radius; z++) {
                    LevelChunk chunk = client.getChunkSource().getChunk(x, z, false);
                    if (chunk != null) chunk.getBlockEntities().values().forEach(manager.blockEntities()::queueAdd);
                }
            }
        });
    }

    /** Pipelines hold shaders read from the game's resources, so a reload of those drops them. */
    public static ResourceManagerReloadListener reloadListener() {
        return manager -> Programs.clear();
    }

    /**
     * Flywheel asks on every level renderer reload. False leaves it to the backends below this one: off, unless
     * VulkanMod's experimental one is enabled.
     */
    static boolean supported() {
        return ChimeraConfig.get().flywheelInstancing() && !demoted;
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
