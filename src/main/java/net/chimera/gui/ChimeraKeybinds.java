// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.chimera.config.ChimeraConfig;
import net.chimera.config.ShaderpackDirectory;
import net.chimera.dlss.Dlss;
import net.chimera.render.ChimeraRenderer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;
import java.util.Locale;

/** Iris's shader key bindings and Chimera's DLSS toggle; at most one acts per tick, in the order below. */
public final class ChimeraKeybinds {
    private static final String CATEGORY = "key.category.chimera.keybinds";
    private static final KeyMapping reload = new KeyMapping(
            "chimera.keybind.reload", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_R, CATEGORY);
    private static final KeyMapping toggleShaders = new KeyMapping(
            "chimera.keybind.toggleShaders", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_K, CATEGORY);
    private static final KeyMapping shaderPackScreen = new KeyMapping(
            "chimera.keybind.shaderPackSelection", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_O, CATEGORY);
    private static final KeyMapping toggleDlss = new KeyMapping(
            "chimera.keybind.toggleDlss", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_J, CATEGORY);

    private ChimeraKeybinds() {}

    public static void register(IEventBus modBus) {
        modBus.addListener(RegisterKeyMappingsEvent.class, event -> {
            event.register(reload);
            event.register(toggleShaders);
            event.register(shaderPackScreen);
            event.register(toggleDlss);
        });
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> handle(Minecraft.getInstance()));
    }

    private static void handle(Minecraft minecraft) {
        if (reload.consumeClick()) {
            reloadPack(minecraft);
        } else if (toggleShaders.consumeClick()) {
            toggleShaders(minecraft);
        } else if (shaderPackScreen.consumeClick() && minecraft.screen == null) {
            minecraft.setScreen(new ShaderPackScreen(null));
        } else if (toggleDlss.consumeClick()) {
            toggleDlss(minecraft);
        }
    }

    /** Turns DLSS on or off for the session; the pack loads again to match. */
    private static void toggleDlss(Minecraft minecraft) {
        tell(minecraft, switch (Dlss.toggle()) {
            case ON -> Component.translatable("chimera.dlss.on", Component.translatable(
                    "chimera.dlss.mode." + Dlss.quality().name().toLowerCase(Locale.ROOT)));
            case OFF -> Component.translatable("chimera.dlss.off");
            case UNAVAILABLE -> Component.translatable("chimera.dlss.unavailable", Dlss.unavailable())
                    .withStyle(ChatFormatting.RED);
            case FAILED -> Component.translatable("chimera.dlss.failed").withStyle(ChatFormatting.RED);
        });
    }

    /** Reloads the running pack from disk, option file included. */
    private static void reloadPack(Minecraft minecraft) {
        if (ChimeraRenderer.reloadPack() == ChimeraRenderer.PackRequestResult.NOT_READY) {
            tell(minecraft, failure("chimera.shaders.reloaded.failure"));
        } else {
            tell(minecraft, Component.translatable("chimera.shaders.reloaded"));
        }
    }

    /** Turns a running pack off, or the saved pack back on, and saves the choice as the selector's toggle does. */
    private static void toggleShaders(Minecraft minecraft) {
        ChimeraConfig config = ChimeraConfig.get();
        if (ChimeraRenderer.selectedPackPath() != null) {
            if (ChimeraRenderer.disablePack() == ChimeraRenderer.PackRequestResult.NOT_READY) {
                tell(minecraft, failure("chimera.shaders.toggled.failure"));
                return;
            }
            config.setSelection(config.shaderPack().orElse(null), false);
            tell(minecraft, Component.translatable("chimera.shaders.disabled"));
            return;
        }
        String name = config.shaderPack().orElse(null);
        Path pack = name == null ? null : ShaderpackDirectory.resolve(ShaderpackDirectory.root(), name).orElse(null);
        if (pack == null) {
            tell(minecraft, Component.translatable("chimera.shaders.toggled.failure",
                    Component.translatable("chimera.shaders.toggled.noPack")).withStyle(ChatFormatting.RED));
            return;
        }
        if (ChimeraRenderer.requestPack(pack) == ChimeraRenderer.PackRequestResult.NOT_READY) {
            tell(minecraft, failure("chimera.shaders.toggled.failure"));
            return;
        }
        config.setSelection(name, true);
        tell(minecraft, Component.translatable("chimera.shaders.toggled", name));
    }

    private static Component failure(String key) {
        return Component.translatable(key, Component.translatable("chimera.shaders.notReady"))
                .withStyle(ChatFormatting.RED);
    }

    private static void tell(Minecraft minecraft, Component message) {
        if (minecraft.player != null) minecraft.player.displayClientMessage(message, false);
    }
}
