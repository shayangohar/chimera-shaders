// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.backend.Backend;
import dev.engine_room.flywheel.api.backend.BackendManager;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.api.visualization.VisualizationManager;
import dev.engine_room.flywheel.lib.backend.SimpleBackend;
import dev.engine_room.flywheel.lib.visualization.VisualizationHelper;
import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.render.BlockEntityVisuals;
import net.chimera.render.ChimeraMainPass;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.InstancedPasses;
import net.chimera.sable.SableMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.level.LevelAccessor;

/** Chimera's Flywheel backend, {@code chimera:instancing}; only loaded when Flywheel is installed. */
public final class FlywheelBackend {
    /**
     * Flywheel starts from the backend its config names, by default the highest priority, and falls back only to
     * lower ones. 900 is reached from the default and from {@code flywheel:indirect} (1000), which never runs on
     * VulkanMod, and comes before VulkanMod's own backend (750).
     */
    private static final int PRIORITY = 900;
    private static Backend backend;
    private static volatile boolean demoted;

    private FlywheelBackend() {
    }

    /** Offers the backend to Flywheel, which chooses it while {@link #supported} holds. */
    public static void register() {
        backend = SimpleBackend.builder()
                .engineFactory(level -> {
                    EntityVisualizers.wrapAll();
                    queueEntities(level);
                    LightSections.Source light = level instanceof ClientLevel client && SableMod.supported()
                            ? ShipLight.of(client) : LightSections.of(level);
                    return new FlywheelEngine(new VulkanDrawer(), new Instancers(), light,
                            FlywheelBackend::idsChanged, FlywheelBackend::demote);
                })
                .priority(PRIORITY)
                .supported(FlywheelBackend::supported)
                .register(ResourceLocation.fromNamespaceAndPath(ChimeraMod.MOD_ID, "instancing"));
        // whatever backend Flywheel runs; with none, there is no manager to take the block entity
        BlockEntityVisuals.claimWith(VisualizationHelper::tryAddBlockEntity);
    }

    /** Flywheel queued the entities already loaded before {@link EntityVisualizers} had visualizers for them all. */
    private static void queueEntities(LevelAccessor level) {
        VisualizationManager manager = VisualizationManager.get(level);
        if (manager == null || !(level instanceof ClientLevel client)) return;
        client.entitiesForRendering().forEach(manager.entities()::queueAdd);
    }

    /** Only the level's own frame can be drawn early, and only by this backend. */
    public static void beginFrame(VisualizationManager manager, RenderContext context) {
        if (!ChimeraEntityBridge.renderingLevel() || context.level() != Minecraft.getInstance().level
                || backend == null || BackendManager.currentBackend() != backend) return;
        InstancedPasses.offerShadowDraw(() -> manager.renderDispatcher().afterEntities(context));
    }

    /** Pipelines hold shaders read from the game's resources, so a reload of those drops them. */
    public static ResourceManagerReloadListener reloadListener() {
        return manager -> Programs.clear();
    }

    /**
     * Flywheel asks on every level renderer reload. False leaves it to the backends below this one: off, unless
     * VulkanMod's own is turned on.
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
        ChimeraMod.LOGGER.error("[chimera] Flywheel instancing stopped after a failed draw. Everything draws"
                + " without it until the switch is turned off and on again", cause);
        reloadLevel(true);
    }

    /**
     * A pack changed ids that visuals were grouped by, with no level reload of its own: two packs without a
     * block.properties, say, whose entity.properties differ.
     */
    private static void idsChanged() {
        ChimeraMod.LOGGER.debug("[chimera] flywheel: pack ids changed under live visuals, reloading the level");
        reloadLevel(false);
    }

    /** The settings switch changed: a failure is forgiven, a failed build is tried again, Flywheel chooses again. */
    public static void switched() {
        demoted = false;
        ChimeraMainPass pass = ChimeraRenderer.getMainPass();
        if (pass != null) pass.forgetLaneVariants();
        reloadLevel(false);
    }

    /** The settings switch for the game's own blocks and items changed. */
    public static void visualsSwitched() {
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
