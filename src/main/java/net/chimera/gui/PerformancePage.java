// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.config.TerrainDepthFirst;
import net.chimera.config.CreateShadows;
import net.chimera.config.Upscaling;
import net.chimera.dlss.Dlss;
import net.chimera.dlss.DlssDownload;
import net.chimera.dlss.DlssGpu;
import net.chimera.dlss.Ngx;
import net.chimera.flywheel.FlywheelBackend;
import net.chimera.flywheel.FlywheelMod;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.ReflexMode;
import net.chimera.framegen.StreamlineDownload;
import net.chimera.fsr.Fsr;
import net.chimera.fsr.FsrVersion;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.HiddenTerrain;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.ShaderDiskCache;
import net.chimera.shaderpack.DlssPackOverrides;
import net.chimera.upscale.UpscaleMode;
import net.chimera.upscale.UpscaleQuality;
import net.chimera.upscale.Upscaler;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.Initializer;
import net.vulkanmod.config.gui.OptionBlock;
import net.vulkanmod.config.option.CyclingOption;
import net.vulkanmod.config.option.Option;
import net.vulkanmod.config.option.OptionPage;
import net.vulkanmod.config.option.PerformanceImpact;
import net.vulkanmod.config.option.RangeOption;
import net.vulkanmod.config.option.SwitchOption;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

/**
 * Chimera's Performance page: upscaling, Frame Generation, the vendors' libraries while they're missing,
 * terrain culling and chunk loading, the shader cache, and Flywheel instancing where Flywheel is installed.
 */
final class PerformancePage {
    /** A choice made on one screen before Apply; any other screen shows the saved value. */
    private static final class Draft<T> {
        private T value;
        private Screen on;

        T get(T saved) {
            return value != null && on == Minecraft.getInstance().screen ? value : saved;
        }

        /**
         * Rebuilds the open screen around {@code next} before the next frame, as a window resize does, once: the
         * rebuild's restored draft calls back here. Queued, as Undo calls this while it walks the pages.
         */
        void set(T next, T saved) {
            if (next.equals(get(saved))) return;
            value = next;
            on = Minecraft.getInstance().screen;
            rebuild(on);
        }

        void clear() {
            value = null;
            on = null;
        }
    }

    /** In megabytes. */
    private static final int SHADER_CACHE_STEP = 64;
    private static final Draft<Upscaling> METHOD = new Draft<>();
    /** Frame Generation's draft, which Reflex's row follows. */
    private static final Draft<Boolean> GENERATING = new Draft<>();

    private PerformancePage() {}

    /** Built on each open and rebuild. */
    static OptionPage page() {
        ChimeraConfig config = ChimeraConfig.get();
        // a library copied in by hand counts once the screen reopens
        Upscaler.findLibraries();
        CyclingOption<Upscaling> method = new CyclingOption<>(Component.translatable("options.chimera.upscaling"),
                Upscaling.values(), config::setUpscaling, config::upscaling);
        method.setTranslator(next -> Component.translatable("options.chimera.upscaling." + key(next)));
        method.setTooltip(PerformancePage::methodTooltip);
        method.setOnChange(() -> METHOD.set(method.getNewValue(), config.upscaling()));

        Upscaling shown = shown(config.upscaling());
        List<Option<?>> first = new ArrayList<>(List.of(method));
        if (DlssDownload.offered()) first.add(new LibraryOption(LibraryOption.Source.DLSS));
        // FSR runs on any card, so its download waits until it's picked
        if (shown == Upscaling.FSR && Fsr.downloadOffered()) first.add(new LibraryOption(LibraryOption.Source.FSR));
        List<OptionBlock> blocks = new ArrayList<>();
        blocks.add(new OptionBlock("", first.toArray(Option<?>[]::new)));
        if (shown != Upscaling.OFF && blocked(shown) == null) blocks.add(upscalingBlock(config, shown));
        blocks.add(frameGenerationBlock(config));
        blocks.add(optimisationsBlock(config));
        blocks.add(shaderCacheBlock(config));
        if (FlywheelMod.installed()) blocks.add(flywheelBlock(config));
        String name = Component.translatable("options.chimera.page.performance").getString();
        return new OptionPage(name, blocks.toArray(OptionBlock[]::new));
    }

    /** The picked method's own settings: its mode, DLSS's model or FSR's version, and the sharpness. */
    private static OptionBlock upscalingBlock(ChimeraConfig config, Upscaling method) {
        String stem = "options.chimera." + key(method);
        CyclingOption<UpscaleMode> mode = new CyclingOption<>(Component.translatable(stem + ".mode"),
                UpscaleMode.values(), config::setDlssMode, () -> config.upscale().mode());
        mode.setTranslator(next -> modeName(method, next));
        mode.setTooltip(next -> modeTooltip(method, next));
        CyclingOption<Ngx.Preset> model = new CyclingOption<>(
                Component.translatable("options.chimera.dlss.model"), Ngx.Preset.values(), config::setDlssModel,
                () -> config.upscale().model());
        model.setTranslator(next -> Component.translatable("options.chimera.dlss.model." + key(next)));
        model.setTooltip(PerformancePage::modelTooltip);
        CyclingOption<FsrVersion> version = new CyclingOption<>(
                Component.translatable("options.chimera.fsr.version"), FsrVersion.values(), config::setFsrVersion,
                () -> config.upscale().fsrVersion());
        version.setTranslator(next -> Component.translatable("options.chimera.fsr.version." + key(next)));
        version.setTooltip(PerformancePage::versionTooltip);
        RangeOption sharpness = new RangeOption(
                Component.translatable("options.chimera.dlss.sharpness"), 0, 100, 5,
                PerformancePage::sharpnessText, config::setDlssSharpness, () -> config.upscale().sharpness());
        sharpness.setTooltip(Component.translatable(stem + ".sharpness.tooltip"));
        String title = Component.translatable("options.chimera.upscaling." + key(method)).getString();
        return new OptionBlock(title, method == Upscaling.DLSS ? new Option<?>[]{mode, model, sharpness}
                : new Option<?>[]{mode, version, sharpness});
    }

    private static OptionBlock optimisationsBlock(ChimeraConfig config) {
        SwitchOption faces = new SwitchOption(Component.translatable("options.chimera.terrainFaceCulling"),
                config::setTerrainFaceCulling, config::terrainFaceCulling);
        faces.setTooltip(Component.translatable("options.chimera.terrainFaceCulling.tooltip"));
        faces.setImpact(PerformanceImpact.HIGH);
        SwitchOption shadows = new SwitchOption(Component.translatable("options.chimera.shadowTerrainCulling"),
                config::setShadowTerrainCulling, config::shadowTerrainCulling);
        shadows.setTooltip(Component.translatable("options.chimera.shadowTerrainCulling.tooltip"));
        shadows.setImpact(PerformanceImpact.MEDIUM);
        CyclingOption<TerrainDepthFirst> depth = new CyclingOption<>(
                Component.translatable("options.chimera.terrainDepthFirst"), TerrainDepthFirst.values(),
                config::setTerrainDepthFirst, config::terrainDepthFirst);
        depth.setTranslator(next -> Component.translatable("options.chimera.terrainDepthFirst." + key(next)));
        depth.setTooltip(Component.translatable("options.chimera.terrainDepthFirst.tooltip"));
        depth.setImpact(PerformanceImpact.HIGH);
        // reloads the chunks, as VulkanMod's own thread setting does, to start the new builder threads
        SwitchOption loading = new SwitchOption(Component.translatable("options.chimera.fastChunkLoading"), on -> {
            if (on == config.fastChunkLoading()) return;
            config.setFastChunkLoading(on);
            ChimeraTerrainPipelines.rebuildLiveLevel("fast chunk loading changed");
        }, config::fastChunkLoading);
        loading.setTooltip(Component.translatable("options.chimera.fastChunkLoading.tooltip"));
        loading.setImpact(PerformanceImpact.MEDIUM);
        String title = Component.translatable("options.chimera.optimizations").getString();
        return new OptionBlock(title, new Option<?>[]{faces, shadows, depth, hiddenTerrain(config), loading});
    }

    /** Hidden Terrain Culling, which reads off and is greyed out where VulkanMod can't draw the way it needs. */
    private static Option<Boolean> hiddenTerrain(ChimeraConfig config) {
        String key = "options.chimera.hiddenTerrainCulling";
        String missing = !HiddenTerrain.supported() ? ".card" : Initializer.CONFIG.indirectDraw ? null : ".indirect";
        SwitchOption hidden = new LockableSwitchOption(Component.translatable(key), on -> {
            if (missing != null || on == config.hiddenTerrainCulling()) return;
            config.setHiddenTerrainCulling(on);
            // it needs the chunks measured
            if (on) ChimeraTerrainPipelines.rebuildLiveLevel("hidden terrain culling turned on");
        }, () -> missing == null && config.hiddenTerrainCulling());
        MutableComponent text = Component.translatable(key + ".tooltip");
        if (missing != null) {
            text.append("\n\n").append(Component.translatable(key + missing).withStyle(ChatFormatting.GOLD));
        }
        hidden.setTooltip(text);
        hidden.setImpact(PerformanceImpact.MEDIUM);
        hidden.setActivationFn(() -> missing == null);
        return hidden;
    }

    /** The compiled shaders kept on disk: how much they may take up, and a button that deletes them. */
    private static OptionBlock shaderCacheBlock(ChimeraConfig config) {
        RangeOption limit = new RangeOption(Component.translatable("options.chimera.shaderCache.limit"),
                0, ChimeraConfig.MAX_SHADER_CACHE_MEGABYTES, SHADER_CACHE_STEP, PerformancePage::megabytesText,
                megabytes -> {
                    config.setShaderCacheMegabytes(megabytes);
                    ShaderDiskCache.trimInBackground();
                }, config::shaderCacheMegabytes);
        limit.setTooltip(Component.translatable("options.chimera.shaderCache.limit.tooltip"));
        ButtonOption clear = new ButtonOption(Component.translatable("options.chimera.shaderCache.clear"),
                PerformancePage::clearText, () -> ShaderDiskCache.keptBytes() > 0L, ShaderDiskCache::clearInBackground);
        clear.setTooltip(Component.translatable("options.chimera.shaderCache.clear.tooltip"));
        // counts what other launches left before the button names it
        ShaderDiskCache.trimInBackground();
        String title = Component.translatable("options.chimera.shaderCache").getString();
        return new OptionBlock(title, new Option<?>[]{limit, clear});
    }

    static Component megabytesText(int megabytes) {
        if (megabytes == 0) return Component.translatable("options.off");
        return Component.literal(megabytes % 1024 == 0 ? megabytes / 1024 + " GB" : megabytes + " MB");
    }

    private static Component clearText() {
        long bytes = ShaderDiskCache.keptBytes();
        if (bytes == 0L) return Component.translatable("options.chimera.shaderCache.empty");
        String size = String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
        return Component.translatable("options.chimera.shaderCache.clear.button", size);
    }

    /**
     * Flywheel's block, with Create's own rows where Create is installed; changing the switch reloads the level,
     * which is when Flywheel chooses its backend.
     */
    private static OptionBlock flywheelBlock(ChimeraConfig config) {
        SwitchOption instancing = new SwitchOption(Component.translatable("options.chimera.flywheel"), on -> {
            if (on == config.flywheelInstancing()) return;
            config.setFlywheelInstancing(on);
            FlywheelBackend.switched();
        }, config::flywheelInstancing);
        instancing.setTooltip(Component.translatable("options.chimera.flywheel.tooltip"));
        instancing.setImpact(PerformanceImpact.HIGH);
        // takes effect on the next game tick: each chain conveyor's visual adds or drops its chains
        SwitchOption chains = new SwitchOption(Component.translatable("options.chimera.flywheel.chains"),
                config::setFlywheelChains, () -> config.flywheelInstancing() && config.flywheelChains());
        chains.setTooltip(Component.translatable("options.chimera.flywheel.chains.tooltip"));
        chains.setImpact(PerformanceImpact.MEDIUM);
        chains.setActivationFn(instancing::getNewValue);
        SwitchOption blockEntities = new SwitchOption(
                Component.translatable("options.chimera.flywheel.blockEntities"), on -> {
            if (on == config.flywheelBlockEntities()) return;
            config.setFlywheelBlockEntities(on);
            FlywheelBackend.visualsSwitched();
        }, config::flywheelBlockEntities);
        blockEntities.setTooltip(Component.translatable("options.chimera.flywheel.blockEntities.tooltip"));
        blockEntities.setImpact(PerformanceImpact.MEDIUM);
        blockEntities.setActivationFn(instancing::getNewValue);
        // takes effect on the next frame
        SwitchOption culling = new SwitchOption(Component.translatable("options.chimera.flywheel.culling"),
                config::setFlywheelCulling, config::flywheelCulling);
        culling.setTooltip(Component.translatable("options.chimera.flywheel.culling.tooltip"));
        culling.setImpact(PerformanceImpact.HIGH);
        culling.setActivationFn(instancing::getNewValue);
        CyclingOption<CreateShadows> shadows = CreateShadowOptions.shadows(config, instancing);
        RangeOption distance = CreateShadowOptions.distance(config, instancing, culling, shadows);
        // takes effect at the next load
        SwitchOption preload = new SwitchOption(Component.translatable("options.chimera.flywheel.preload"),
                config::setFlywheelPreload, config::flywheelPreload);
        preload.setTooltip(Component.translatable("options.chimera.flywheel.preload.tooltip"));
        preload.setImpact(PerformanceImpact.LOW);
        preload.setActivationFn(instancing::getNewValue);
        // chains follow instancing off; back on, they return to what was applied, or on
        instancing.setOnChange(() -> chains.setNewValue(instancing.getNewValue()
                && (!instancing.getAppliedValue() || chains.getAppliedValue())));
        boolean create = FlywheelMod.drawsCreate();
        String title = Component.translatable("options.chimera.flywheel.block" + (create ? "" : ".plain")).getString();
        return new OptionBlock(title, create
                ? new Option<?>[]{instancing, chains, blockEntities, culling, shadows, distance, preload}
                : new Option<?>[]{instancing, blockEntities, culling, preload});
    }

    /** The multiplier goes as far as the GPU has said it generates, which it says once Frame Generation has run. */
    private static OptionBlock frameGenerationBlock(ChimeraConfig config) {
        String reason = FrameGeneration.unavailable();
        int most = most(FrameGeneration.maxMultiplierKnown(), FrameGeneration.maxMultiplier(),
                config.frameGenerationMost(), config.frameGeneration());
        Integer[] choices = IntStream.concat(IntStream.of(0),
                IntStream.rangeClosed(FrameGenerationSettings.MIN_MULTIPLIER, most)).boxed().toArray(Integer[]::new);
        CyclingOption<Integer> frames = new LockableCyclingOption<>(
                Component.translatable("options.chimera.frameGeneration"), choices,
                multiplier -> setFrames(config, multiplier), () -> frames(config.frameGeneration(), most));
        frames.setTranslator(PerformancePage::framesText);
        frames.setTooltip(next -> framesTooltip(next, reason));
        // a setting left on where Frame Generation can't run still turns off
        frames.setActivationFn(() -> reason == null || config.frameGeneration().enabled());
        frames.setOnChange(() -> GENERATING.set(frames.getNewValue() != 0, config.frameGeneration().enabled()));
        String title = Component.translatable("options.chimera.frameGeneration").getString();
        if (StreamlineDownload.offered()) {
            return new OptionBlock(title, new Option<?>[]{frames,
                    new LibraryOption(LibraryOption.Source.FRAME_GENERATION)});
        }
        return new OptionBlock(title, new Option<?>[]{frames, reflexOption(config, generating())});
    }

    /** Reflex's mode, a setting of its own; beside Frame Generation, which holds it on, Off isn't offered. */
    private static CyclingOption<ReflexMode> reflexOption(ChimeraConfig config, boolean generating) {
        String reason = FrameGeneration.reflexUnavailable();
        ReflexMode[] choices = generating ? new ReflexMode[]{ReflexMode.ON, ReflexMode.BOOST} : ReflexMode.values();
        CyclingOption<ReflexMode> reflex = new LockableCyclingOption<>(
                Component.translatable("options.chimera.reflex"), choices, config::setReflex,
                () -> reflex(config.frameGeneration().reflex(), generating));
        reflex.setTranslator(next -> Component.translatable("options.chimera.reflex." + key(next)));
        reflex.setTooltip(next -> reflexTooltip(next, reason, generating));
        // a mode left on where Reflex can't run still turns off
        reflex.setActivationFn(() -> reason == null
                || !generating && config.frameGeneration().reflex() != ReflexMode.OFF);
        return reflex;
    }

    /** Reflex's mode as the page shows it: the saved one, and on at least beside Frame Generation. */
    static ReflexMode reflex(ReflexMode saved, boolean generating) {
        return generating && saved == ReflexMode.OFF ? ReflexMode.ON : saved;
    }

    private static Component reflexTooltip(ReflexMode mode, String reason, boolean generating) {
        MutableComponent text = Component.translatable("options.chimera.reflex.tooltip");
        Component state = reflexState(mode, reason, generating);
        if (state != null) text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
        return text;
    }

    private static Component reflexState(ReflexMode mode, String reason, boolean generating) {
        if (reason != null) return Component.literal(reason);
        if (mode == ReflexMode.OFF) {
            String turnedOff = FrameGeneration.turnedOff();
            return turnedOff == null ? null : Component.literal(turnedOff);
        }
        if (!FrameGeneration.active()) return Component.translatable("options.chimera.reflex.restart");
        return generating ? Component.translatable("options.chimera.reflex.held") : null;
    }

    /** The most frames on offer: the GPU's count, else the larger of its remembered count and the saved multiplier. */
    static int most(boolean known, int reported, int remembered, FrameGenerationSettings saved) {
        return known ? reported : Math.max(remembered, saved.multiplier());
    }

    /** The saved multiplier as the page shows it: what is saved, running or not, and no more than the most. */
    static int frames(FrameGenerationSettings saved, int most) {
        return saved.enabled() ? Math.min(saved.multiplier(), most) : 0;
    }

    private static void setFrames(ChimeraConfig config, int multiplier) {
        config.setFrameGeneration(multiplier != 0);
        if (multiplier != 0) config.setFrameGenerationMultiplier(multiplier);
    }

    private static Component framesText(int multiplier) {
        return multiplier == 0 ? Component.translatable("options.off") : Component.literal(multiplier + "x");
    }

    /** Says why Frame Generation can't run, or what stands between the setting and generated frames. */
    private static Component framesTooltip(int multiplier, String reason) {
        MutableComponent text = Component.translatable("options.chimera.frameGeneration.tooltip");
        Component state = framesState(multiplier, reason);
        if (state != null) text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
        return text;
    }

    private static Component framesState(int multiplier, String reason) {
        if (reason != null) return Component.literal(reason);
        if (multiplier == 0) {
            String turnedOff = FrameGeneration.turnedOff();
            return turnedOff == null ? null : Component.literal(turnedOff);
        }
        if (!FrameGeneration.active()) {
            // a GPU that has never said what it makes says so once Streamline starts
            boolean unknown = ChimeraConfig.get().frameGenerationMost() <= FrameGenerationSettings.MIN_MULTIPLIER;
            return Component.translatable("options.chimera.frameGeneration.restart" + (unknown ? ".more" : ""));
        }
        if (Minecraft.getInstance().options.enableVsync().get()) {
            return Component.translatable("options.chimera.frameGeneration.vsync");
        }
        if (ChimeraRenderer.loadedPack() == null) return Component.translatable("options.chimera.frameGeneration.pack");
        if (ChimeraRenderer.packLacksHand()) return Component.translatable("options.chimera.frameGeneration.hand");
        return null;
    }

    /** Runs the applied settings. */
    static void apply() {
        METHOD.clear();
        GENERATING.clear();
        Upscaler.configure(ChimeraConfig.get().upscale());
        FrameGeneration.configure(ChimeraConfig.get().frameGeneration());
        Minecraft minecraft = Minecraft.getInstance();
        if (ChimeraConfig.get().frameGeneration().enabled() && minecraft.options.enableVsync().get()) {
            // nothing generates beside VSync; VsyncLock keeps it off from here
            minecraft.options.enableVsync().set(false);
            minecraft.options.save();
            rebuild(minecraft.screen);
        }
    }

    /** Rebuilds {@code screen} before the next frame, as a window resize does, if it is still open. */
    private static void rebuild(Screen screen) {
        Minecraft minecraft = Minecraft.getInstance();
        minecraft.tell(() -> {
            if (screen != null && minecraft.screen == screen) screen.resize(minecraft, screen.width, screen.height);
        });
    }

    /** The method picked on this screen before Apply, else the saved one. */
    static Upscaling shown(Upscaling saved) {
        return METHOD.get(saved);
    }

    /** Whether Frame Generation can run and is on, as picked on this screen before Apply, else as saved. */
    static boolean generating() {
        return FrameGeneration.unavailable() == null
                && GENERATING.get(ChimeraConfig.get().frameGeneration().enabled());
    }

    /** Why {@code method} can't run, or null when it can. */
    static Component blocked(Upscaling method) {
        if (Upscaler.failed(method)) return Component.translatable("options.chimera.upscaling.failed", method.name());
        String reason = Upscaler.unavailable(method);
        return reason == null ? null : Component.literal(reason);
    }

    private static Component methodTooltip(Upscaling method) {
        MutableComponent text = Component.translatable("options.chimera.upscaling." + key(method) + ".tooltip");
        Component state = methodState(method);
        if (state != null) text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
        return text;
    }

    private static Component methodState(Upscaling method) {
        Component blocked = blocked(method);
        if (blocked != null) return blocked;
        if (method == Upscaling.OFF) return Fsr.turnedOff() == null ? null : Component.literal(Fsr.turnedOff());
        return method == ChimeraConfig.get().upscaling() ? packState() : null;
    }

    /** What the upscaler left of the loaded pack's own TAA; none until a pack has loaded with it on. */
    private static Component packState() {
        ChimeraRenderer.LoadedPack loaded = ChimeraRenderer.loadedPack();
        if (loaded == null || !Upscaler.running() || !DlssPackOverrides.enabled()) return null;
        DlssPackOverrides.Overrides dlss = loaded.options().dlss();
        String key = "options.chimera.dlss.pack." + key(dlss.state());
        return switch (dlss.state()) {
            case OFF -> Component.translatable(key, Upscaler.name(), dlss.family());
            case PARTIAL -> Component.translatable(key, dlss.family());
            case UNKNOWN -> Component.translatable(key, String.join(", ", dlss.unknown().keySet()));
            case NONE -> Component.translatable(key);
        };
    }

    private static Component modeName(Upscaling method, Enum<?> mode) {
        return Component.translatable("chimera." + key(method) + ".mode." + key(mode));
    }

    /** Auto names the mode it picks for the window as it is now. */
    private static Component modeTooltip(Upscaling method, UpscaleMode mode) {
        MutableComponent text = Component.translatable(
                "options.chimera." + key(method) + ".mode." + key(mode) + ".tooltip");
        if (mode != UpscaleMode.AUTO) return text;
        UpscaleQuality now = mode.quality(Minecraft.getInstance().getWindow().getWidth(),
                Minecraft.getInstance().getWindow().getHeight());
        return text.append("\n\n").append(Component.translatable("options.chimera.dlss.mode.auto.now",
                modeName(method, now)).withStyle(ChatFormatting.GOLD));
    }

    /** Auto says what it picks on this GPU. */
    private static Component modelTooltip(Ngx.Preset model) {
        MutableComponent text = Component.translatable("options.chimera.dlss.model." + key(model) + ".tooltip");
        DlssGpu gpu = Dlss.gpu();
        if (model != Ngx.Preset.AUTO || gpu == null) return text;
        String picks = gpu.fp8() ? "options.chimera.dlss.model.auto.fp8" : "options.chimera.dlss.model.auto.older";
        return text.append("\n\n").append(Component.translatable(picks, gpu.name()).withStyle(ChatFormatting.GOLD));
    }

    /** Auto says what runs now and what a restart brings, and FSR 4 why it can't run. */
    private static Component versionTooltip(FsrVersion version) {
        MutableComponent text = Component.translatable("options.chimera.fsr.version." + key(version) + ".tooltip");
        Component state = null;
        if (version == FsrVersion.AUTO && Fsr.runs() != null) {
            state = Component.translatable("options.chimera.fsr.version.auto.now"
                    + (Fsr.fsr4AwaitsRestart() ? ".restart" : ""), Fsr.runs());
        } else if (version == FsrVersion.FSR4 && Fsr.fsr4Unavailable() != null) {
            state = Component.translatable("options.chimera.fsr.version.fsr4.unavailable", Fsr.fsr4Unavailable());
        }
        return state == null ? text : text.append("\n\n").append(state.copy().withStyle(ChatFormatting.GOLD));
    }

    private static Component sharpnessText(int percent) {
        return percent == 0 ? Component.translatable("options.off") : Component.literal(percent + "%");
    }

    static String key(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
