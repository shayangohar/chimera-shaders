// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.systems.RenderSystem;
import net.chimera.ChimeraMod;
import net.chimera.config.ChimeraConfig;
import net.chimera.config.Upscaling;
import net.chimera.dlss.Dlss;
import net.chimera.framegen.FrameGeneration;
import net.chimera.framegen.FrameGenerationSettings;
import net.chimera.framegen.ReflexMode;
import net.chimera.render.shader.ChimeraEntityBridge;
import net.chimera.render.shader.ChimeraSkyBridge;
import net.chimera.render.shader.ChimeraTerrainPipelines;
import net.chimera.render.shader.ObjectMotionUniforms;
import net.chimera.render.shader.PackUniformProvider;
import net.chimera.render.shader.ShaderDiskCache;
import net.chimera.render.shader.TerrainVertexUniforms;
import net.chimera.render.vertex.ObjectMotionHistory;
import net.chimera.shaderpack.CullingDirectives;
import net.chimera.shaderpack.DlssPackOverrides;
import net.chimera.shaderpack.ParticleDirectives;
import net.chimera.shaderpack.ScreenOverlayDirectives;
import net.chimera.shaderpack.ShadowCullingPlan;
import net.chimera.shaderpack.SkyDirectives;
import net.chimera.shaderpack.StagedOptions;
import net.chimera.shaderpack.WeatherDirectives;
import net.chimera.upscale.Upscale;
import net.chimera.upscale.Upscaler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.VRenderSystem;
import net.vulkanmod.vulkan.pass.MainPass;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

/**
 * Swaps Chimera's main pass in for VulkanMod's once a pack loads, and hands the frame back to the host pass
 * when Chimera cannot run.
 */
public final class ChimeraRenderer {

    private static boolean ready;
    private static boolean installed;
    private static boolean screenMode;
    private static boolean screenOpen;
    /** Whether Chimera reinstalls at the next frame boundary, after a pack change or a deferred install. */
    private static boolean resumeAfterVariant;
    /**
     * False after a failed pack rebuild leaves the host renderer in charge, so the pack is not retried every
     * frame. The next pack request sets it again.
     */
    private static boolean chimeraEnabled = true;
    private static boolean noPackLogged;
    private static MainPass hostPass;
    private static ChimeraMainPass chimeraPass;

    public enum PackRequestResult {
        QUEUED,
        ALREADY_ACTIVE,
        NOT_READY
    }

    private ChimeraRenderer() {}

    /**
     * A {@code -D} debug switch, on when set to anything but {@code false}; unlike Boolean.getBoolean, a bare
     * {@code -Dname} is on.
     */
    public static boolean debugFlag(String name) {
        String value = System.getProperty(name);
        return value != null && !"false".equalsIgnoreCase(value);
    }

    public static void onHostRendererReady() {
        Renderer renderer = Renderer.getInstance();
        if (renderer == null || ready) {
            return;
        }

        MainPass current = renderer.getMainPass();
        if (current == null) {
            ChimeraMod.LOGGER.warn("[chimera] VulkanMod has no main pass; Chimera stays idle");
            return;
        }
        if (!ChimeraDevice.dynamicRendering()) {
            ChimeraMod.LOGGER.debug("[chimera] no dynamic rendering; Chimera stays idle");
            return;
        }

        hostPass = current;
        ShaderDiskCache.open(FMLPaths.GAMEDIR.get().resolve("chimera").resolve("shader-cache"),
                () -> (long) ChimeraConfig.get().shaderCacheMegabytes() << 20);
        DepthFirstProofs.open(FMLPaths.GAMEDIR.get().resolve("chimera").resolve("depth-first.txt"));
        // before the main pass and the terrain pipelines build the terrain and shadow configs
        TerrainVertexUniforms.register();
        ObjectMotionUniforms.register();
        chimeraPass = new ChimeraMainPass();
        renderer.addOnResizeCallback(ChimeraRenderer::refreshIdleHostPass);
        ready = true;

        ChimeraTerrainPipelines.init();

        ChimeraMod.LOGGER.debug("[chimera] host main pass: {}", hostPass.getClass().getName());
        chimeraEnabled = true;
        install();
    }

    /**
     * Resizes the host pass while Chimera's is current, since VulkanMod resizes only the current main pass; a
     * stale host depth texture would let the hand clip into the world after shaders turn off.
     */
    private static void refreshIdleHostPass() {
        if (hostPass != null && Renderer.getInstance().getMainPass() != hostPass) {
            hostPass.onResize();
        }
    }

    /**
     * Cleans Chimera's pass at VulkanMod's final teardown unless it is installed, since VulkanMod cleans only
     * the installed pass. Any failure, an Error included, is logged so the rest of the teardown runs.
     */
    public static void beforeHostCleanup() {
        ChimeraMainPass pass = chimeraPass;
        boolean installedPass = pass != null && Renderer.getInstance().getMainPass() == pass;
        ready = false;
        if (pass == null || installedPass) {
            return;
        }
        try {
            pass.cleanUp();
        } catch (Throwable failure) {
            ChimeraMod.LOGGER.error("[chimera] final cleanup of the idle Chimera pass failed", failure);
        }
    }

    public static boolean isReady() {
        return ready;
    }

    public static PackRequestResult requestPack(Path path) {
        if (!ready || chimeraPass == null) {
            return PackRequestResult.NOT_READY;
        }
        if (!chimeraPass.queuePackChange(path, false)) {
            return PackRequestResult.ALREADY_ACTIVE;
        }
        chimeraEnabled = true;
        return PackRequestResult.QUEUED;
    }

    public static PackRequestResult reloadPack() {
        if (!ready || chimeraPass == null) {
            return PackRequestResult.NOT_READY;
        }
        if (!chimeraPass.queuePackReload()) {
            return PackRequestResult.ALREADY_ACTIVE;
        }
        chimeraEnabled = true;
        return PackRequestResult.QUEUED;
    }

    public static PackRequestResult disablePack() {
        return requestPack(null);
    }

    /** The pack rendering now, or the queued one when a change is pending; null for vanilla. */
    public static Path selectedPackPath() {
        return ready && chimeraPass != null ? chimeraPass.selectedPackPath() : null;
    }

    /** A loaded pack and the options it was loaded with. */
    public record LoadedPack(Path path, StagedOptions options) {}

    /** The pack loaded now, whatever is queued; null when none is. */
    public static LoadedPack loadedPack() {
        return ready && chimeraPass != null ? chimeraPass.loadedPack() : null;
    }

    public static String packStatus() {
        if (!ready || chimeraPass == null) {
            return "Chimera pack: renderer not ready";
        }
        String status = chimeraPass.packStatus() + ", renderer=" + (installed ? "chimera" : "vanilla");
        List<String> failures = PackFailureNotices.statusLines();
        return failures.isEmpty() ? status : status + "\nFailures this load:\n" + String.join("\n", failures);
    }

    /** Frame Generation's line while it is on, else Reflex's while that is; null with both off. */
    private static String frameGenerationLine(boolean pack) {
        FrameGenerationSettings settings = FrameGeneration.settings();
        if (settings.enabled()) return "[Chimera] Frame Generation: " + FrameGeneration.status(pack);
        return settings.reflex() == ReflexMode.OFF ? null : "[Chimera] Reflex: " + FrameGeneration.reflexStatus();
    }

    /** F3's lines below the system information, as Iris's MixinDebugScreenOverlay. */
    public static List<String> debugLines() {
        List<String> lines = new ArrayList<>(List.of("",
                "[Chimera] Version: " + ChimeraMod.version(), ""));
        Path pack = selectedPackPath();
        if (pack == null) {
            lines.add("[Chimera] Shaders are disabled");
            String generation = frameGenerationLine(false);
            if (generation != null) lines.add(generation);
            return lines;
        }
        String name = PackSessionLifecycle.packLabel(pack);
        lines.add("[Chimera] Shaderpack: " + name + PackFailureNotices.label(name));
        LoadedPack loaded = loadedPack();
        if (loaded != null && !loaded.path().equals(pack)) loaded = null;
        if (loaded != null) lines.add("[Chimera] " + loaded.options().profileInfo());
        lines.addAll(dlssDebugLines(loaded));
        String generation = frameGenerationLine(loaded != null);
        if (generation != null) lines.add(generation);
        lines.add("[Chimera] Color space: " + ChimeraConfig.get().colorSpace().name());
        return lines;
    }

    /**
     * The upscaler's mode and render size, then what the load left of the pack's TAA and the pass it follows, kept
     * short beside F3's left column; none where DLSS can't run and FSR isn't picked.
     */
    private static List<String> dlssDebugLines(LoadedPack loaded) {
        if (!Upscaler.running()) {
            if (ChimeraConfig.get().upscaling() == Upscaling.FSR) return List.of("[Chimera] FSR: off");
            return Dlss.unavailable() == null ? List.of("[Chimera] DLSS: off") : List.of();
        }
        Upscale upscale = chimeraPass == null ? null : chimeraPass.targets.upscale();
        String method = "[Chimera] " + Upscaler.name() + ": ";
        String mode = method + (upscale == null ? "on" : Component.translatable("chimera."
                + Upscaler.name().toLowerCase(Locale.ROOT) + ".mode."
                + upscale.quality().name().toLowerCase(Locale.ROOT)).getString() + " " + upscale.width() + "x"
                + upscale.height())
                + (Upscaler.variant().isEmpty() ? "" : ", " + Upscaler.variant());
        // a pack loaded before DLSS went on has no TAA status until it loads again
        String pack = packTaaNote(loaded)
                + (chimeraPass != null && chimeraPass.session.packPostChainActive && chimeraPass.postTail.active()
                        ? ", after " + chimeraPass.postTail.stage() : "");
        return pack.isEmpty() ? List.of(mode) : List.of(mode, method + pack.substring(2));
    }

    /** What the load left of the pack's TAA, or that the player keeps DLSS's hands off it. */
    private static String packTaaNote(LoadedPack loaded) {
        if (loaded == null) return "";
        if (!Upscaler.changesPackTaa()) return ", pack TAA left alone";
        return DlssPackOverrides.enabled() ? ", " + loaded.options().dlss().status() : "";
    }

    /** F3's shadow line, Iris's shadow lines in one (C: sections kept of those that cast); empty without a pack. */
    public static List<String> shadowDebugLines() {
        if (!packProjectionActive()) return List.of();
        ChimeraShadowMap shadowMap = chimeraPass.shadowPass.shadowMap;
        if (!chimeraPass.session.shadowUse.runs() || !shadowMap.isInitialized()) {
            return List.of("", "[Chimera] Shadows: not used by pack");
        }
        if (chimeraPass.shadowPass.shadowDistanceInForce() == 0) {
            return List.of("", "[Chimera] Shadows: off, shadow distance 0");
        }
        return List.of("", "[Chimera] Shadows: " + shadowMap.debugInfo() + ", C: "
                + ShadowSectionQueue.sectionCounts() + ", " + ChimeraShadowCasters.counts());
    }

    /**
     * The shadow distance the loaded pack forces on the player's Max Shadow Distance, for the
     * settings page; empty with no pack or none forced, as Iris answers with no pipeline.
     */
    public static OptionalInt forcedShadowDistance() {
        ShadowCullingPlan culling = chimeraPass != null && chimeraPass.packLoaded()
                ? chimeraPass.session.shadowCulling : null;
        return culling == null ? OptionalInt.empty() : culling.forcedDistanceChunks();
    }

    /** The loaded pack's own rule for the shadows of Create's parts; null with no pack or one without shadows. */
    public static PackCreateShadows packCreateShadows() {
        return chimeraPass != null && chimeraPass.packLoaded() ? chimeraPass.shadowPass.packCreateShadows() : null;
    }

    /** Applies pending pack work before VulkanMod begins a new main command buffer. */
    public static void beforeMainCommandBuffer() {
        HiddenTerrain.beginFrame();
        if (!ready || chimeraPass == null) {
            return;
        }
        // VulkanMod's texture matrix copy starts uninitialised, and packs read it as gl_TextureMatrix[0];
        // a zero matrix samples a hand's skin black until the first glint draw
        VRenderSystem.setTextureMatrix(RenderSystem.getTextureMatrix());
        // material maps build with or without a pack, since atlas uploads arrive either way
        chimeraPass.pumpMaterialMapBuilds();
        chimeraPass.targets.refreshWorldResourcesIfDue();
        ChimeraTerrainPipelines.rebuildingOnce(ChimeraRenderer::changePackAtFrameBoundary);
        // after any pack change above, so one pack's teardown and the next one's install upload the atlas once
        PackAtlasMipmaps.reconcile();
    }

    /** Hands a pending pack change or dimension variant to the host, applies it, and resumes Chimera. */
    private static void changePackAtFrameBoundary() {
        if (chimeraPass.hasPendingPackChange() && installed) {
            Renderer.getInstance().setMainPass(hostPass);
            ChimeraTerrainPipelines.disable();
            ChimeraEntityBridge.setEnabled(false);
            ChimeraSkyBridge.setEnabled(false);
            installed = false;
            resumeAfterVariant = chimeraEnabled;
            ChimeraMod.LOGGER.debug("[chimera] host renders during the pack change");
        }
        if (!chimeraPass.applyPendingPackVariantAtFrameBoundary()) {
            return;
        }
        boolean liveLevel = Minecraft.getInstance().level != null;
        // a first pack load installs too, since with no pack Chimera never took the frame
        boolean packArrived = !screenMode && chimeraPass.packLoaded();
        if (chimeraEnabled && (resumeAfterVariant || packArrived || (screenMode && liveLevel)) && !installed) {
            if (install()) {
                resumeAfterVariant = false;
                screenMode = false;
                ChimeraMod.LOGGER.debug("[chimera] resumed");
            }
        }
    }

    /** Chimera's pass owns the frame, so its world segments may run. */
    public static boolean segmentsActive() {
        return installed && !screenMode;
    }

    /** This frame's world renders for a loaded pack. */
    public static boolean packProjectionActive() {
        return segmentsActive() && chimeraPass != null && chimeraPass.packLoaded();
    }

    /** Whether the loaded pack still draws the world; one that failed stays loaded. */
    public static boolean packDraws() {
        return packProjectionActive() && !chimeraPass.packRuntimeRejected();
    }

    /** Whether a loaded pack draws nothing until another load, as it failed. */
    static boolean packFailed() {
        return !chimeraEnabled || chimeraPass != null && chimeraPass.packRuntimeRejected();
    }

    /** True while Chimera's shadow pass records (ChimeraShadowProjectionMixin). */
    public static boolean shadowPassActive() {
        return chimeraPass != null && chimeraPass.shadowPass.shadowPassActive;
    }

    /** The screen overlay switches of the pack rendering this frame's world; null when none does. */
    public static ScreenOverlayDirectives packScreenOverlays() {
        return packProjectionActive() ? chimeraPass.screenOverlays() : null;
    }

    /** The sky switches of the pack rendering this frame's world; null when none does. */
    public static SkyDirectives packSkyDirectives() {
        return packDraws() ? chimeraPass.skyDirectives() : null;
    }

    /** The weather switches of the pack rendering this frame's world; null when none does. */
    public static WeatherDirectives packWeatherDirectives() {
        return packDraws() ? chimeraPass.weatherDirectives() : null;
    }

    /** Where this frame's pack draws particles against its deferred passes; null keeps NeoForge's split. */
    public static ParticleDirectives.Ordering packParticleOrdering() {
        return packProjectionActive() ? chimeraPass.packPlan.particleDirectives().ordering() : null;
    }

    /** Whether this frame's pack sets frustum.culling=false; false without a pack, as in Iris. */
    public static boolean packDisablesFrustumCulling() {
        CullingDirectives culling = packProjectionActive() ? chimeraPass.cullingDirectives() : null;
        return culling != null && !culling.frustumCulling();
    }

    /** Whether the pack that draws would show a see-through entity as a solid one (blendsSeeThroughEntities). */
    public static boolean packFillsSeeThroughEntities() {
        return packDraws() && !chimeraPass.packPlan.blendsSeeThroughEntities();
    }

    /** The installed pack's separateEntityDraws, as Iris's batched entity rendering reads it; false with no pack. */
    public static boolean packSeparatesEntityDraws() {
        return packProjectionActive() && chimeraPass.packPlan.particleDirectives().separateEntityDraws();
    }

    /**
     * Whether Chimera's level segment may open, starting a new frame first when a nested runTick submitted the
     * outer one. The new frame boundary may hand the frame to the host, so ownership is checked again.
     */
    public static boolean beginLevelSegments() {
        if (!segmentsActive()) {
            // Chimera's own terrain may still draw, and DLSS upscales none of it
            PackUniformProvider.setClipJitter(0, 0);
            return false;
        }
        if (!Renderer.isRecording()) {
            ChimeraMod.LOGGER.debug("[chimera] level segment: resuming a frame a nested tick submitted");
            Renderer.getInstance().beginFrame();
        }
        boolean active = segmentsActive();
        if (active && chimeraPass != null) chimeraPass.upscale.beginFrame();
        else PackUniformProvider.setClipJitter(0, 0);
        return active;
    }

    /** The world and the hand are drawn and the interface isn't yet: Frame Generation takes its inputs. */
    public static void afterLevel() {
        if (chimeraPass != null && segmentsActive()) chimeraPass.frameFeed.capture();
    }

    /** The camera's overlays are drawn, and the interface proper follows. */
    public static void afterCameraOverlays() {
        if (chimeraPass != null && segmentsActive()) chimeraPass.frameFeed.afterOverlays();
    }

    public static void afterScreenBlur() {
        if (chimeraPass != null && segmentsActive()) chimeraPass.frameFeed.afterBlur();
    }

    public static ChimeraMainPass getMainPass() {
        return chimeraPass;
    }

    /** Whether the running pack has no hand pipelines, so vanilla draws the hand over its finished frame. */
    public static boolean packLacksHand() {
        return chimeraPass != null && chimeraPass.packLacksHand();
    }

    /** The pack's render size; viewWidth and viewHeight report it, as Iris reports its main target's. */
    public static PackRenderSize packRenderSize() {
        if (chimeraPass != null) return chimeraPass.targets.renderSize();
        var window = Minecraft.getInstance().getWindow();
        return new PackRenderSize(window.getWidth(), window.getHeight());
    }

    private static boolean install() {
        if (!ready || installed) {
            return installed;
        }
        if (!chimeraPass.packLoaded()) {
            // no pack: the frame stays vanilla, as in Iris
            if (!noPackLogged) {
                noPackLogged = true;
                ChimeraMod.LOGGER.info("[chimera] Shaders are disabled");
            }
            resumeAfterVariant = false;
            return false;
        }

        if (!chimeraPass.prepareForInstall()) {
            // requested while the command buffer still records; retried at the next frame boundary
            resumeAfterVariant = true;
            ChimeraMod.LOGGER.debug("[chimera] install deferred to the next frame");
            return false;
        }
        Renderer.getInstance().setMainPass(chimeraPass);
        ChimeraTerrainPipelines.enable();
        ChimeraEntityBridge.setEnabled(!chimeraPass.packRuntimeRejected() && ChimeraEntityBridge.isInstalled());
        ChimeraSkyBridge.setEnabled(!chimeraPass.packRuntimeRejected() && ChimeraSkyBridge.isInstalled());
        installed = true;
        noPackLogged = false;
        ChimeraMod.LOGGER.debug("[chimera] installed");
        return true;
    }

    public static void setScreenOpen(boolean open) {
        screenOpen = open;
        if (chimeraPass != null) {
            chimeraPass.scheduleScreenResourceReset();
        }
    }

    /** Hands the frame to the host until a live level returns, for a screen without a level or a level unload. */
    private static void legacyUnhand() {
        Renderer.getInstance().endRenderPass();
        Renderer.getInstance().setMainPass(hostPass);
        ChimeraTerrainPipelines.disable();
        ChimeraEntityBridge.setEnabled(false);
        ChimeraSkyBridge.setEnabled(false);
        // reset the global state VulkanMod reads at pipeline bind to host defaults before the host records
        VRenderSystem.enableDepthTest();
        VRenderSystem.depthMask(true);
        VRenderSystem.enableCull();
        VRenderSystem.enableBlend();
        VRenderSystem.colorMask(true, true, true, true);
        // install() returns early while installed is set, and Chimera's pass would never come back
        installed = false;
        resumeAfterVariant = false;
        screenMode = true;
    }

    /** Leaves the host renderer active after a failed Chimera variant rebuild. */
    static void fallbackToHostRenderer() {
        if (installed) {
            Renderer.getInstance().endRenderPass();
            Renderer.getInstance().setMainPass(hostPass);
        }
        ChimeraTerrainPipelines.disable();
        ChimeraEntityBridge.setEnabled(false);
        ChimeraSkyBridge.setEnabled(false);
        VRenderSystem.enableDepthTest();
        VRenderSystem.depthMask(true);
        VRenderSystem.enableCull();
        VRenderSystem.enableBlend();
        VRenderSystem.colorMask(true, true, true, true);
        installed = false;
        screenMode = false;
        resumeAfterVariant = false;
        chimeraEnabled = false;
        ChimeraMod.LOGGER.warn("[chimera] pack variant failed; rendering vanilla");
    }

    public static void enterScreenMode() {
        if (Minecraft.getInstance().level != null) {
            // over a live level Chimera keeps rendering and the menu blur composes with its frame
            // PostPassM ends any open pass before its barriers; draws to the main target rebind Chimera's aux pass
            ChimeraMod.LOGGER.debug("[chimera] screen open; rendering continues");
            return;
        }

        // no live level (loading and transition screens): the level teardown and swap around these frames
        // breaks Chimera's image transitions, so the host renders
        if (!installed) {
            return;
        }
        legacyUnhand();
        ChimeraMod.LOGGER.debug("[chimera] screen without a level; host renders until it closes");
    }

    /** A level unloading under an open screen hands the frame to the host until a live level returns. */
    public static void onLevelUnloaded() {
        ShadowSectionQueue.release();
        HiddenTerrain.release();
        // its owners would keep the level alive
        ObjectMotionHistory.shared().clear();
        if (!screenOpen || screenMode || !installed) {
            return;
        }

        legacyUnhand();
        ChimeraMod.LOGGER.debug("[chimera] level unloaded; host renders");
    }

    /**
     * Selects the pack's dimension variant for the new level. If Chimera handed the frame to the host, it
     * reinstalls at the next frame boundary.
     */
    public static void onLevelLoaded(ClientLevel level) {
        ShadowSectionQueue.release();
        HiddenTerrain.release();
        if (chimeraPass != null && level != null) {
            chimeraPass.onLevelChanged(level.dimension().location().toString());
        }
        if (!screenOpen || !screenMode) {
            return;
        }

        ChimeraMod.LOGGER.debug("[chimera] level loaded; resuming at the next frame boundary");
    }
}
