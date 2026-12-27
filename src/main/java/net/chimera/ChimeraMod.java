// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera;

import net.chimera.command.ChimeraCommands;
import net.chimera.dh.DhMod;
import net.chimera.dh.DistantHorizons;
import net.chimera.flywheel.FlywheelBackend;
import net.chimera.flywheel.FlywheelMod;
import net.chimera.gui.ChimeraKeybinds;
import net.chimera.gui.ChimeraSettingsPage;
import net.chimera.gui.ShaderPackScreen;
import net.chimera.render.ChimeraMaterialReloadListener;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.PackFailureNotices;
import net.chimera.sable.SableMod;
import net.chimera.sable.Ships;
import net.chimera.shaderpack.PackTemporaryRoots;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFileInfo;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.CustomizeGuiOverlayEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(value = ChimeraMod.MOD_ID, dist = Dist.CLIENT)
public final class ChimeraMod {
    public static final String MOD_ID = "chimera";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    private static String version;

    public ChimeraMod(IEventBus modBus, ModContainer container) {
        version = container.getModInfo().getVersion().toString();
        LOGGER.info("[chimera] Chimera {}", version);
        NeoForge.EVENT_BUS.addListener(RegisterClientCommandsEvent.class,
                event -> ChimeraCommands.register(event.getDispatcher()));
        // a pack failure found before the player is in a world waits for one, as Iris's notice does
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> PackFailureNotices.flush());
        // F3 lines on the sides Iris uses
        NeoForge.EVENT_BUS.addListener(CustomizeGuiOverlayEvent.DebugText.class, event -> {
            event.getLeft().addAll(ChimeraRenderer.shadowDebugLines());
            event.getRight().addAll(ChimeraRenderer.debugLines());
        });
        ChimeraKeybinds.register(modBus);
        ChimeraSettingsPage.register();
        PackTemporaryRoots.sweepInBackground();
        // Flywheel closes its backend registry when the first resource load begins
        if (FlywheelMod.installed()) FlywheelBackend.register();
        if (SableMod.supported()) Ships.register();
        if (DhMod.supported()) DistantHorizons.register();
        if (DhMod.outdated() != null) {
            LOGGER.warn("[chimera] Distant Horizons {} loaded; its terrain needs {} or newer", DhMod.outdated(),
                    DhMod.OLDEST);
        }
        modBus.addListener(RegisterClientReloadListenersEvent.class, event -> {
            event.registerReloadListener(ChimeraMaterialReloadListener.live());
            if (FlywheelMod.installed()) event.registerReloadListener(FlywheelBackend.reloadListener());
        });
        // the mod list's Config button opens the pack selector, as Iris's does
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new ShaderPackScreen(parent));
    }

    /** The mod version, known before NeoForge constructs the mod, which is after Vulkan and the first pack load. */
    public static String version() {
        if (version == null) version = loadingVersion();
        return version;
    }

    /** The version in NeoForge's loading mod list; "dev" outside NeoForge. */
    private static String loadingVersion() {
        LoadingModList mods = LoadingModList.get();
        ModFileInfo file = mods == null ? null : mods.getModFileById(MOD_ID);
        if (file == null) return "dev";
        return file.getMods().stream().filter(mod -> mod.getModId().equals(MOD_ID)).findFirst()
                .map(mod -> mod.getVersion().toString()).orElse("dev");
    }
}
