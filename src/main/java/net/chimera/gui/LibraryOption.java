// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.dlss.Dlss;
import net.chimera.dlss.DlssDownload;
import net.chimera.dlss.LibraryDownload;
import net.chimera.framegen.StreamlineDownload;
import net.chimera.fsr.Fsr;
import net.chimera.fsr.FsrLibraries;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.gui.VOptionScreen;

import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/** A Performance page button that downloads a vendor's libraries once the player accepts their licence. */
final class LibraryOption extends ButtonOption {
    /** What a button downloads, and where to; {@code key} is the stem of its translation keys. */
    record Source(String key, LibraryDownload download, BiConsumer<Executor, Runnable> start, URI licence,
                  Supplier<Path> folder) {
        static final Source DLSS = new Source("options.chimera.dlss.library", DlssDownload.DOWNLOAD,
                DlssDownload::start, DlssDownload.LICENCE, Dlss::folder);
        static final Source FRAME_GENERATION = new Source("options.chimera.frameGeneration.library",
                StreamlineDownload.DOWNLOAD, StreamlineDownload.DOWNLOAD::start, DlssDownload.LICENCE, Dlss::folder);
        static final Source FSR = new Source("options.chimera.fsr.library", FsrLibraries.DOWNLOAD,
                FsrLibraries::start, FsrLibraries.LICENCE, Fsr::folder);
        static final Source FSR_FRAME_GENERATION = new Source("options.chimera.frameGeneration.fsr.library",
                FsrLibraries.FRAMES_DOWNLOAD, FsrLibraries.FRAMES_DOWNLOAD::start, FsrLibraries.LICENCE, Fsr::folder);
    }

    LibraryOption(Source source) {
        super(Component.translatable(source.key()), () -> label(source),
                () -> source.download().state() != LibraryDownload.State.RUNNING, () -> open(source));
        setTooltip(unused -> tooltip(source));
    }

    private static Component label(Source source) {
        return switch (source.download().state()) {
            // once done, the page rebuilds without this row
            case READY, DONE -> Component.translatable(source.key() + ".download");
            case RUNNING -> Component.translatable(source.key() + ".downloading", source.download().percent());
            case FAILED -> Component.translatable(source.key() + ".retry");
        };
    }

    /** After a failure, also why and where the libraries go by hand. */
    private static Component tooltip(Source source) {
        MutableComponent text = Component.translatable(source.key() + ".tooltip");
        if (source.download().state() != LibraryDownload.State.FAILED) return text;
        return text.append("\n\n").append(Component.translatable(source.key() + ".failed",
                source.download().failure(), source.folder().get().toString()).withStyle(ChatFormatting.GOLD));
    }

    /** Shows the licence's terms; accepting starts the download and returns to the options. */
    private static void open(Source source) {
        Minecraft minecraft = Minecraft.getInstance();
        Screen options = minecraft.screen;
        minecraft.setScreen(new LicenceScreen(source, accepted -> {
            minecraft.setScreen(options);
            if (accepted) source.start().accept(minecraft, () -> rebuild(minecraft));
        }));
    }

    /** Rebuilds an open options screen, so the page offers what the libraries run. */
    private static void rebuild(Minecraft minecraft) {
        if (minecraft.screen instanceof VOptionScreen screen) screen.resize(minecraft, screen.width, screen.height);
    }
}
