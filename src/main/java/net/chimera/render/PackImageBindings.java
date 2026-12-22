// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import com.mojang.blaze3d.systems.RenderSystem;
import net.chimera.shaderpack.PackPipelines;
import net.chimera.shaderpack.PackResourcePlan;
import net.chimera.shaderpack.ProgramImageBindingManifest;
import net.vulkanmod.gl.GlSampler;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.texture.VTextureSelector;
import net.vulkanmod.vulkan.texture.VulkanImage;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.lwjgl.vulkan.VK10.*;

/** Binds each pack program's images for a draw and restores the host bindings afterwards. */
final class PackImageBindings {
    private final ChimeraMainPass pass;
    private Map<String, VulkanImage> servedDepth;

    final Map<GraphicsPipeline, ProgramImages> programImages = new IdentityHashMap<>();

    static final ProgramImageBindingManifest IDENTITY_IMAGES = new ProgramImageBindingManifest(List.of(
            new ProgramImageBindingManifest.Entry("Sampler0", 0, 1, 63,
                    ProgramImageBindingManifest.Kind.COLOR_TARGET, "colortex0", 0, 0, "colortex0")));
    private static final ProgramImages IDENTITY = ProgramImages.of("identity", IDENTITY_IMAGES, Set.of());

    static final ProgramImageBindingTransaction.Store<ChimeraTextureBindingState.Snapshot> IMAGE_STORE =
            new ProgramImageBindingTransaction.Store<>() {
                public ChimeraTextureBindingState.Snapshot capture(int slot) {
                    return ChimeraTextureBindingState.capture(slot, VTextureSelector.getImage(slot));
                }
                public boolean available(ChimeraTextureBindingState.Snapshot value) {
                    return value != null && value.image() != null;
                }
                public void bind(int slot, ChimeraTextureBindingState.Snapshot value) {
                    VTextureSelector.bindTexture(slot, value.image());
                    ChimeraTextureBindingState.restore(slot, value);
                }
                public void restore(int slot, ChimeraTextureBindingState.Snapshot value) {
                    bind(slot, value);
                }
            };

    PackImageBindings(ChimeraMainPass pass) {
        this.pass = pass;
    }

    public ProgramImageBindingTransaction<ChimeraTextureBindingState.Snapshot> bindDescriptorImages(
            GraphicsPipeline pipeline) {
        ProgramImages program = this.programImages.get(pipeline);
        // fullscreen passes and terrain layers already hold a transaction with their exact graph inputs
        if (program == null || program.fullscreen()
                || (!pass.shadowPass.shadowPassActive && pass.packGeometryBindings != null)) return null;
        return bindProgramImages(pipeline);
    }

    /**
     * Binds {@code pipeline}'s images before its descriptors upload; an output resolve binds colortex0 alone.
     * Null for a pipeline with no pack program.
     */
    public ProgramImageBindingTransaction<ChimeraTextureBindingState.Snapshot> bindProgramImages(
            GraphicsPipeline pipeline, VulkanImage[] colors, VulkanImage fallback,
            DrawMaterialContext drawContext) {
        ProgramImages program = this.programImages.get(pipeline);
        if (program == null) {
            if (!pass.outputResolve.owns(pipeline)) return null;
            program = IDENTITY;
        }
        return bind(program, colors, fallback, drawContext);
    }

    /**
     * Binds the images a pass owns across all its draws. Host textures and material maps follow each draw's
     * albedo, so each draw binds those itself (bindDescriptorImages).
     */
    public ProgramImageBindingTransaction<ChimeraTextureBindingState.Snapshot> bindPassImages(
            GraphicsPipeline pipeline) {
        ProgramImages program = this.programImages.get(pipeline);
        if (program == null) return null;
        ProgramImageBindingManifest owned = new ProgramImageBindingManifest(program.manifest().entries().stream()
                .filter(entry -> !followsDraw(entry.kind())).toList());
        // no material map entry remains, so no draw context is read
        return bind(ProgramImages.of(program.name(), owned, program.shadowSamplerSymbols()),
                null, null, null);
    }

    /**
     * The texture on the overlay unit, or white when the render type has none: GL samples an opaque texel from
     * the empty unit, so entityColor comes out zero.
     */
    private static ChimeraTextureBindingState.Snapshot overlay(int unit) {
        GlTexture texture = GlTexture.getTexture(RenderSystem.getShaderTexture(unit));
        VulkanImage image = texture == null ? null : texture.getVulkanImage();
        return new ChimeraTextureBindingState.Snapshot(image != null ? image : VTextureSelector.getWhiteTexture(),
                0L);
    }

    private static boolean followsDraw(ProgramImageBindingManifest.Kind kind) {
        return kind == ProgramImageBindingManifest.Kind.HOST_TEXTURE
                || kind == ProgramImageBindingManifest.Kind.MATERIAL_MAP;
    }

    private ProgramImageBindingTransaction<ChimeraTextureBindingState.Snapshot> bind(
            ProgramImages bound, VulkanImage[] colors, VulkanImage fallback, DrawMaterialContext drawContext) {
        boolean biased = bound.jittered() && WorldMipBias.bias() != 0.0F;
        return ProgramImageBindingTransaction.bind(bound.name(), bound.manifest(), IMAGE_STORE,
                entry -> asGl(entry.slot(), resolve(bound, entry, colors, fallback, drawContext), biased));
    }

    private ChimeraTextureBindingState.Snapshot resolve(ProgramImages bound,
            ProgramImageBindingManifest.Entry entry, VulkanImage[] colors, VulkanImage fallback,
            DrawMaterialContext drawContext) {
        if (entry.kind() == ProgramImageBindingManifest.Kind.HOST_TEXTURE) {
            int hostSlot = PackResourcePlan.HOST_TEXTURE_SLOTS.get(entry.resourceKey());
            return PackResourcePlan.HOST_BOUND_SLOTS.contains(hostSlot)
                    ? IMAGE_STORE.capture(hostSlot) : overlay(hostSlot);
        }
        if (entry.kind() == ProgramImageBindingManifest.Kind.MATERIAL_MAP) {
            // the context was captured before any slot capture, so the resolver sees the draw unchanged
            if (pass.materials.materialMapOwner == null) return null;
            return pass.materials.materialMapOwner.resolveDrawMaterial(drawContext, entry.resourceKey());
        }
        if (bound.depthOnly() && (entry.kind() == ProgramImageBindingManifest.Kind.COLOR_TARGET
                || entry.kind() == ProgramImageBindingManifest.Kind.DEPTH_TARGET)) {
            // a colour target may be the attachment, and the depth would be captured for nothing
            return new ChimeraTextureBindingState.Snapshot(VTextureSelector.getWhiteTexture(), 0L);
        }
        VulkanImage image = entry.kind() == ProgramImageBindingManifest.Kind.TARGET_IMAGE
                && bound.world()
                ? pass.packPostTargets.worldStorageImage(PackResourcePlan.targetIndex(entry.resourceKey()))
                : entryImage(entry, colors, fallback);
        return new ChimeraTextureBindingState.Snapshot(image,
                image == null ? 0L : pass.shadowPass.shadowSamplerFor(bound, entry, image));
    }

    /**
     * {@code bound} with its slot's sampler changed to sample as OpenGL does (SamplerProfile.asGl), and when
     * {@code biased}, at DLSS's mip bias.
     */
    private static ChimeraTextureBindingState.Snapshot asGl(int slot, ChimeraTextureBindingState.Snapshot bound,
            boolean biased) {
        if (bound == null || bound.image() == null) return bound;
        long sampler = bound.samplerOverride() != 0L ? bound.samplerOverride()
                : GlSampler.resolveSampler(slot, bound.image());
        SamplerProfile known = KnownSamplers.host().asGl(sampler, EdgeClampedImages.contains(bound.image()));
        long gl = known == null ? sampler : known.id();
        if (biased) gl = WorldMipBias.apply(gl);
        return gl == sampler ? bound : new ChimeraTextureBindingState.Snapshot(bound.image(), gl);
    }

    /** The image one target, depth, shadow, pack or advanced manifest entry binds this draw. */
    private VulkanImage entryImage(ProgramImageBindingManifest.Entry entry, VulkanImage[] colors,
            VulkanImage fallback) {
        return switch (entry.kind()) {
            case COLOR_TARGET -> PackPostChain.resolvePackColorInput(
                    PackResourcePlan.targetIndex(entry.resourceKey()), colors, fallback);
            case DEPTH_TARGET -> depthTargetImage(entry.resourceKey());
            case SHADOW_DEPTH -> shadowDepthImage(entry.resourceKey());
            case SHADOW_COLOR ->
                    pass.shadowPass.shadowMap.shadowColor(PackResourcePlan.shadowColorIndex(entry.resourceKey()));
            case PACK_TEXTURE -> pass.packResourceOwner == null ? null
                    : pass.packResourceOwner.image(entry.resourceKey());
            case ADVANCED_IMAGE -> pass.packAdvancedImageOwner == null ? null
                    : pass.packAdvancedImageOwner.image(entry.resourceKey());
            // a pass's colorimgN is the image the chain reads now; a hand program's resolves in resolve()
            case TARGET_IMAGE -> pass.packPostTargets.storageSource(Renderer.getCommandBuffer(),
                    PackResourcePlan.targetIndex(entry.resourceKey()));
            case CENTER_DEPTH -> pass.packCenterDepth == null ? null : pass.packCenterDepth.image();
            case MATERIAL_MAP -> throw new AssertionError();
            case HOST_TEXTURE -> throw new AssertionError();
        };
    }

    /** Depth snapshots served in place of the frame's, scaled to the passes after DLSS; null serves the frame's. */
    void serveDepth(Map<String, VulkanImage> depth) {
        this.servedDepth = depth;
    }

    /**
     * A depth snapshot, the last capture until this frame's. depthtex0 falls back to the live world depth once
     * that is readable; before then, sampling the attachment would be a feedback loop.
     */
    private VulkanImage depthTargetImage(String name) {
        VulkanImage served = this.servedDepth == null ? null : this.servedDepth.get(name);
        if (served != null) return served;
        if (!name.equals("depthtex0")) return pass.packDepthTargets.sampledImage(name);
        VulkanImage depth = pass.packDepthTargets.image(name);
        if (depth != null) return depth;
        if (!pass.depth.hdrDepthReadable || pass.targets.hdrFramebuffer == null) {
            return pass.packDepthTargets.sampledImage(name);
        }
        return pass.targets.hdrFramebuffer.getDepthAttachment();
    }

    /**
     * shadowtex1 is the opaque-only shadow depth and shadowtex0 the full one. A shadow program reads
     * shadowtex1 from its copy, never from the attachment the pass draws into.
     */
    VulkanImage shadowDepthImage(String name) {
        ChimeraShadowMap shadowMap = pass.shadowPass.shadowMap;
        if (shadowMap.getShadowFramebuffer() == null) {
            return null;
        }
        if (!name.equals("shadowtex1")) return shadowMap.getShadowFramebuffer().getDepthAttachment();
        return pass.shadowPass.shadowPassActive ? shadowMap.opaqueDepthCopy() : shadowMap.opaqueDepth();
    }

    /** Binds a program's images at a draw: the chain's sources for a fullscreen program, else the targets. */
    public ProgramImageBindingTransaction<ChimeraTextureBindingState.Snapshot> bindProgramImages(
            GraphicsPipeline pipeline) {
        ProgramImages program = this.programImages.get(pipeline);
        boolean fullscreen = program != null && program.fullscreen();
        return bindProgramImages(pipeline,
                fullscreen ? pass.packPostTargets.sourceImages() : pass.packPostTargets.worldImages(),
                hdrColor(), program != null && program.materialMaps() ? DrawMaterialContext.captureLive() : null);
    }

    private VulkanImage hdrColor() {
        return pass.targets.hdrFramebuffer == null ? null : pass.targets.hdrFramebuffer.getColorAttachment();
    }

    /**
     * Whether every target and depth snapshot the water program samples can be bound, so the resolver will not
     * reject the draw. depthtex0 counts while it can still be captured before the layer draws.
     */
    boolean packTranslucentInputsReady(PackPipelines.PackTerrain water) {
        return packTranslucentInputsReady(water.pipeline());
    }

    /** The same for any translucent program's pipeline. */
    boolean packTranslucentInputsReady(GraphicsPipeline pipeline) {
        ProgramImages program = this.programImages.get(pipeline);
        if (program == null) return false;
        for (ProgramImageBindingManifest.Entry entry : program.manifest().entries()) {
            boolean ready = switch (entry.kind()) {
                case COLOR_TARGET -> pass.packPostTargets.isConfigured()
                        && PackPostChain.resolvePackColorInput(PackResourcePlan.targetIndex(entry.resourceKey()),
                                pass.packPostTargets.worldImages(), hdrColor()) != null;
                case DEPTH_TARGET -> pass.packDepthTargets.image(entry.resourceKey()) != null
                        || entry.resourceKey().equals("depthtex0") && pass.depth.drawnDepthCapturable();
                default -> true;
            };
            if (!ready) return false;
        }
        return true;
    }

    /**
     * Readies a program's images before attachments open, host geometry passes included. Stored targets stay in
     * the general layout until its run ends (releaseWorldStorage).
     */
    public void prepareProgramImages(GraphicsPipeline pipeline) {
        ProgramImages program = this.programImages.get(pipeline);
        if (program == null) return;
        boolean drawnDepth = pass.depth.needsDrawnDepth(pipeline);
        boolean advanced = pass.packAdvancedImageOwner != null
                && pass.packAdvancedImageOwner.needsGraphicsTransition(program.manifest());
        List<Integer> stored = program.storedTargets();
        boolean storage = !stored.isEmpty() && !pass.packPostTargets.holdsWorldStorage(stored);
        if (!drawnDepth && !advanced && !storage) return;
        boolean resume = Renderer.getInstance().getBoundRenderPass() != null;
        if (resume) Renderer.getInstance().endRenderPass();
        try {
            if (drawnDepth) pass.depth.captureDrawnDepth(Renderer.getCommandBuffer());
            if (advanced) {
                pass.packAdvancedImageOwner.prepareGraphicsImages(Renderer.getCommandBuffer(), program.manifest());
            }
            if (storage) pass.packPostTargets.holdWorldStorage(Renderer.getCommandBuffer(), stored);
        } finally {
            if (resume) pass.rebindMainTarget();
        }
    }

    /** The targets {@code pipeline}'s program stores to as colorimgN; none for a pipeline with no pack program. */
    public List<Integer> worldStorageTargets(GraphicsPipeline pipeline) {
        ProgramImages program = pipeline == null ? null : this.programImages.get(pipeline);
        return program == null ? List.of() : program.storedTargets();
    }

    /**
     * Moves a hand run's stored targets back to the sampled layout, since VulkanMod moves no image out of
     * GENERAL ("Unexpected value:1").
     */
    public void releaseWorldStorage() {
        if (!pass.packPostTargets.holdsWorldStorage()) return;
        boolean resume = Renderer.getInstance().getBoundRenderPass() != null;
        if (resume) Renderer.getInstance().endRenderPass();
        try {
            pass.packPostTargets.releaseWorldStorage(Renderer.getCommandBuffer());
        } finally {
            if (resume) pass.rebindMainTarget();
        }
    }
}
