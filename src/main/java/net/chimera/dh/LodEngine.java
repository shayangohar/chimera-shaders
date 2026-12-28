// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainRenderPass;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiAntiAliasRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiBlockTextureAtlas;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiDebugWireframeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFarFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFogRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiGenericRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiMetaRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiModelTable;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiSsaoRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTerrainRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTestTriangleRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiVanillaFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainContainerUniformBufferWrapper;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import com.seibel.distanthorizons.api.objects.render.IDebugBox;
import com.seibel.distanthorizons.api.objects.util.IDhApiReadOnlyList;
import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.PackLods;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.render.Uploads;
import net.chimera.render.vertex.TerrainFaces;
import net.chimera.shaderpack.LodPlan;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.phys.Vec3;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import org.joml.Matrix4f;

/**
 * Distant Horizons' rendering engine on VulkanMod. Distant Horizons builds the terrain and says what to draw; this
 * keeps it on the GPU and draws it.
 *
 * <p>Distant Horizons calls the renderers, the atlas, the model table and the buffers on the render thread.
 * {@link #getTerrainVertexFormat}, {@link #getBlockId}, {@link #createLodContainerUniformWrapper} and
 * {@link LodBoxBuffer#updateCpuSideVertexData} are called on its workers.
 */
final class LodEngine extends AbstractDhApiRenderDefinition {
    /** Nothing goes with a section but its place, which {@link LodFrame#section} keeps. */
    private static final IDhApiTerrainContainerUniformBufferWrapper NOTHING =
            new IDhApiTerrainContainerUniformBufferWrapper() {
                @Override
                public void tryUpload(IDhApiTerrainBufferContainer container) {
                }

                @Override
                public void close() {
                }
            };

    /** A minute. */
    static final int KEPT_TICKS = 1200;

    interface Owner {
        /** An error the engine can't go on after. */
        void failed(Throwable failure);

        /** LODs that found no room are missing. */
        void outOfMemory();
    }

    final Owner owner;
    private final LodSettings settings;
    private final LodPages pages;
    private final LodAtlas atlas = new LodAtlas();
    private final LodModels models = new LodModels();
    private final Uploads uploads = new Uploads();
    final LodFrame frame = new LodFrame();
    private final PlainLods plain = new PlainLods();
    private final ShadedLods shaded = new ShadedLods();
    private final LodCasters casters = new LodCasters();
    /** Whether what Distant Horizons gives now is drawn later, by {@link #cast} and {@link #drawGathered}. */
    private boolean gathering;
    /** Those that may have boxes in the pages. */
    private final Set<LodBoxBuffer> held = new HashSet<>();
    private int ticks;
    /** For NONE nothing is kept: a shader pack has no LODs, or the engine failed. */
    private PackLods.Showing showing = PackLods.Showing.PLAIN;

    private final IDhApiMetaRenderer pass = new IDhApiMetaRenderer() {
        @Override
        public void runRenderPassSetup(DhApiRenderParam param) {
            guarded(() -> {
                frame.begin(param, Minecraft.getInstance().gameRenderer.getMainCamera().getPosition());
                // the player's switch for the game's own terrain
                if (!TerrainFaces.enabled()) frame.whole();
            });
        }

        @Override
        public void runRenderPassCleanup(DhApiRenderParam param) {
            if (!gathering) drawGathered();
        }

        /** The LODs are in the world's image already. */
        @Override
        public void copyToMcTexture(DhApiRenderParam param) {
        }

        @Override
        public void clearDhDepthAndColorTextures(DhApiRenderParam param) {
        }
    };
    private final IDhApiTerrainRenderer terrain = (param, part, sections) -> guarded(() -> collect(part, sections));
    /** Comes amid the terrain, and applies to what came before. A pack has its own. */
    private final IDhApiSsaoRenderer occlusion = param -> {
        if (showing == PackLods.Showing.PLAIN) frame.occlude();
    };
    /** Comes after the terrain it applies to, which is why nothing is drawn before the pass ends. */
    private final IDhApiFogRenderer fog = (param, wanted) -> frame.fog = wanted;
    /** Only asked for while the player has it on. A pack or an upscaler smooths the LODs with the rest. */
    private final IDhApiAntiAliasRenderer smoothing = param -> frame.smooth = showing == PackLods.Showing.PLAIN;
    private final IDhApiGenericRenderer boxes = new IDhApiGenericRenderer() {
        @Override
        public void preRender(DhApiRenderParam param) {
        }

        @Override
        public void render(DhApiRenderParam param, IDhApiRenderableBoxGroup group) {
            guarded(() -> collect(group, group.getRenderVertexBufferContainer()));
        }

        @Override
        public void postRender(DhApiRenderParam param) {
        }

        @Override
        public void close() {
        }
    };
    /** Not a part of a pass: {@link DistantHorizons#fade} has it called later in the frame. */
    private final IDhApiVanillaFadeRenderer fade = param -> guarded(() -> {
        if (showing == PackLods.Showing.PLAIN) plain.fade();
    });
    private final IDhApiBlockTextureAtlas textures = new IDhApiBlockTextureAtlas() {
        @Override
        public void tryCreateOrResize(int width, int height) {
            guarded(() -> atlas.resize(width, height));
        }

        @Override
        public void beforeWriteToTexture() {
        }

        @Override
        public void writeToTexture(ByteBuffer pixels, int x, int y, int width, int height) {
            guarded(() -> atlas.write(pixels, x, y, width, height));
        }

        @Override
        public void afterWriteToTexture() {
            guarded(atlas::upload);
        }
    };
    private final IDhApiModelTable table = new IDhApiModelTable() {
        @Override
        public void tryCreateOrResize(int entries) {
            guarded(() -> models.resize(entries));
        }

        @Override
        public void writeEntries(ByteBuffer entries, int first, int count) {
            guarded(() -> models.write(entries, first, count));
        }
    };

    LodEngine(LodSettings settings, Owner owner) {
        this(settings, owner, new LodMemory());
    }

    LodEngine(LodSettings settings, Owner owner, LodPages.Memory memory) {
        this.settings = settings;
        this.owner = owner;
        this.pages = new LodPages(memory);
    }

    /** Makes what the first frame with LODs would otherwise wait for. */
    void prepare() {
        plain.prepare();
    }

    /** Before Distant Horizons is asked for the LODs of the frame's own view. */
    void beginFrame() {
        plain.beginFrame();
    }

    void show(PackLods.Showing showing) {
        this.showing = showing;
        if (showing != PackLods.Showing.PLAIN) plain.rest();
    }

    private boolean resting() {
        return showing == PackLods.Showing.NONE;
    }

    /**
     * Once a client tick, whether anything draws or not. Distant Horizons lets go of boxes without a word, and leaves
     * those in use out of many frames too, such as clouds behind the camera.
     *
     * @param idle whether nothing is to be drawn, so that all boxes and empty pages can go
     */
    void tick(boolean idle) {
        ticks++;
        held.removeIf(boxes -> boxes.unused(idle ? 0 : KEPT_TICKS));
        if (idle) pages.trim();
        plain.tick(idle);
    }

    int ticks() {
        return ticks;
    }

    /** Passes a failure on instead of throwing it: Distant Horizons would switch its rendering off. */
    private void guarded(Runnable work) {
        if (resting()) return;
        try {
            work.run();
        } catch (RuntimeException | LinkageError failure) {
            owner.failed(failure);
        }
    }

    /** Null while resting, or without room. See-through quads are known by the first one's colour. */
    LodPages.Range store(ByteBuffer quads) {
        boolean water = quads.remaining() >= LodPages.QUAD_BYTES && quads.get(quads.position() + 15) != -1;
        return store(quads, water ? LodPages.Kind.WATER : LodPages.Kind.SOLID);
    }

    /** The same for boxes, which {@link #tick} gives back once they are not drawn any more. */
    LodPages.Range store(ByteBuffer quads, LodBoxBuffer boxes) {
        held.add(boxes);
        return store(quads, LodPages.Kind.BOXES);
    }

    private LodPages.Range store(ByteBuffer quads, LodPages.Kind kind) {
        if (resting() || quads.remaining() < LodPages.QUAD_BYTES) return null;
        try {
            LodPages.Range range = pages.store(quads, kind);
            if (range == null) owner.outOfMemory();
            return range;
        } catch (RuntimeException | LinkageError failure) {
            owner.failed(failure);
            return null;
        }
    }

    void free(LodPages.Range range) {
        pages.free(range);
    }

    /**
     * Has {@code ask} make Distant Horizons give the frame's LODs, with those outside the view that cast shadows, to be
     * drawn once it returns.
     *
     * @param faces the sides that may face the light, or all where the pack needs whatever Iris draws
     */
    void gather(Runnable ask, ShadowCullingFrustum shadow, int faces, Vec3 camera, LevelHeightAccessor level) {
        casters.begin(shadow, camera, level.getMinBuildHeight(), level.getMaxBuildHeight());
        gathering = true;
        try {
            ask.run();
            if (faces != TerrainFaces.ALL) frame.light(shadow, faces);
        } finally {
            gathering = false;
        }
    }

    /** The view's LODs alone are wanted from now on. */
    void gatherNone() {
        casters.end();
    }

    /** Draws the gathered LODs that cast shadows, opaque ones or water, into the shadow map under way. */
    void cast(GraphicsPipeline pipeline, boolean water) {
        if ((water ? frame.waterCasters : frame.casters).count() == 0 || !Renderer.isRecording()) return;
        upload();
        shaded.cast(pipeline, frame, models.buffer(), water);
    }

    /** Draws the gathered LODs that the view shows, all but water under a pack. */
    void drawGathered() {
        guarded(this::draw);
        frame.end();
    }

    private void collect(EDhApiTerrainRenderPass part, IDhApiReadOnlyList<? extends IDhApiTerrainBufferContainer> all) {
        LodDraws draws = part == EDhApiTerrainRenderPass.TRANSPARENT ? frame.water : frame.solids();
        for (int i = 0; i < all.size(); i++) {
            IDhApiTerrainBufferContainer container = all.get(i);
            DhApiVec3i corner = container.getMinCornerBlockPos();
            IDhApiVertexBufferWrapper[] buffers = switch (part) {
                case TRANSPARENT -> container.getVboTransparentWrappers();
                case OPAQUE_WITHOUT_SSAO -> container.getVboWithoutSsaoWrappers();
                default -> container.getVboOpaqueWrappers();
            };
            int section = casters.seen(corner) ? collect(draws, buffers, corner, -1) : -1;
            if (!gathering || !casters.casts(corner)) continue;
            section = collect(frame.casters, buffers, corner, section);
            // Distant Horizons gives water once the shadow map is long drawn
            if (part == EDhApiTerrainRenderPass.OPAQUE) {
                collect(frame.waterCasters, container.getVboTransparentWrappers(), corner, section);
            }
        }
    }

    /** Adds a section's buffers and returns the number their draws name it by, {@code section} unless that is -1. */
    private int collect(LodDraws draws, IDhApiVertexBufferWrapper[] buffers, DhApiVec3i corner, int section) {
        for (IDhApiVertexBufferWrapper buffer : buffers) {
            if (!(buffer instanceof LodBuffer held) || held.range() == null) continue;
            if (section < 0) section = frame.section(corner);
            draws.add(held.range(), section);
        }
        return section;
    }

    private void collect(IDhApiRenderableBoxGroup group, IDhApiGenericObjectVertexBufferContainer container) {
        if (!(container instanceof LodBoxBuffer boxes) || !wanted(group)) return;
        LodPages.Range range = boxes.drawn();
        if (range != null) {
            frame.boxes().add(range, frame.group(group, boxes.base()));
        } else if (boxes.takeMissing()) {
            group.triggerBoxChange();
        }
    }

    /** Whether the pack that draws the world, if any, has these boxes drawn. */
    private boolean wanted(IDhApiRenderableBoxGroup group) {
        if (showing != PackLods.Showing.PACK) return true;
        LodPlan plan = ChimeraRenderer.getMainPass().lods().plan();
        // by the name Iris goes by (LodRendererEvents)
        return plan.generic() && (plan.clouds() || !group.getResourceLocationPath().equalsIgnoreCase("Clouds"));
    }

    /** Draws what one of Distant Horizons' passes asked for: all at once, or under a pack in two passes. */
    private void draw() {
        boolean pack = showing == PackLods.Showing.PACK;
        if (frame.empty() || !pack && atlas.image() == null || !Renderer.isRecording()) return;
        upload();
        if (pack) {
            shaded.draw(frame, models.buffer());
        } else {
            drawPlain();
        }
    }

    private void upload() {
        pages.submit();
        // also makes sure that there is a table to bind
        models.buffer().upload(uploads);
        uploads.submit();
    }

    private void drawPlain() {
        DhApiRenderParam param = frame.param;
        Matrix4f clip = LodFrameValues.clip(param.mcProjectionMatrix, param.dhProjectionMatrix,
                param.mcModelViewMatrix);
        float globe = LodFrameValues.globe(settings);
        if (globe == 0) {
            frame.place(clip, LodFrameValues.nearCut(param.nearClipPlane, settings), models.reach());
        } else if (param.farClipPlane > 2 * Math.abs(globe)) {
            // halfway round it sides turn over, and sooner high up in a hollow one
            frame.whole();
        }
        Matrix4f gameClip = LodFrameValues.gameClip(param.mcProjectionMatrix, param.mcModelViewMatrix);
        plain.draw(new PlainLods.Inputs(frame, models.buffer(), atlas.image()), new LodFrameValues.View(clip, gameClip,
                (float) frame.cameraHeight(), param.nearClipPlane, param.farClipPlane,
                settings.chunkDistance().getValue() * 16,
                param.clientLevelWrapper.getMaxHeight()), settings);
    }

    @Override
    public String getName() {
        return "Chimera (VulkanMod)";
    }

    @Override
    public EDhApiDepthDirection getDepthDirection() {
        return EDhApiDepthDirection.REVERSE_Z;
    }

    @Override
    public EDhApiDepthRange getDepthRange() {
        return EDhApiDepthRange.ZERO_TO_POS_ONE;
    }

    /** What Distant Horizons believes the game uses; it takes no engine that says otherwise. */
    @Override
    public EDhApiRenderingApi getRenderApi() {
        return EDhApiRenderingApi.OPEN_GL;
    }

    @Override
    public boolean isNativeRenderer() {
        return false;
    }

    @Override
    public EDhApiTerrainVertexFormat getTerrainVertexFormat() {
        return EDhApiTerrainVertexFormat.INDEXED_POS_TEXTURE_SIZE_COLORS_OFFSET_BLOCK_MATERIAL_META;
    }

    @Override
    public IDhApiMetaRenderer getMetaRenderer() {
        return pass;
    }

    @Override
    public IDhApiTerrainRenderer getTerrainRenderer() {
        return terrain;
    }

    @Override
    public IDhApiFogRenderer getFogRenderer() {
        return fog;
    }

    @Override
    public IDhApiGenericRenderer getGenericRenderer() {
        return boxes;
    }

    @Override
    public IDhApiBlockTextureAtlas getTextureAtlasWrapper() {
        return textures;
    }

    @Override
    public IDhApiModelTable getModelTableWrapper() {
        return table;
    }

    @Override
    public IDhApiVertexBufferWrapper createVboWrapper(String name) {
        return new LodBuffer(this);
    }

    @Override
    public IDhApiTerrainContainerUniformBufferWrapper createLodContainerUniformWrapper() {
        return NOTHING;
    }

    @Override
    public IDhApiGenericObjectVertexBufferContainer createGenericObjectVboContainer() {
        return new LodBoxBuffer(this);
    }

    @Override
    public IDhApiVanillaFadeRenderer getVanillaFadeRenderer() {
        return fade;
    }

    @Override
    public IDhApiSsaoRenderer getSsaoRenderer() {
        return occlusion;
    }

    /** The LODs' own shaders see to it ({@code beforeFarPlane}). */
    @Override
    public IDhApiFarFadeRenderer getFarFadeRenderer() {
        return param -> { };
    }

    @Override
    public IDhApiAntiAliasRenderer getAntiAliasRenderer() {
        return smoothing;
    }

    // not drawn

    @Override
    public IDhApiTestTriangleRenderer getTestTriangleRenderer() {
        return param -> { };
    }

    @Override
    public IDhApiDebugWireframeRenderer getDebugWireframeRenderer() {
        return new IDhApiDebugWireframeRenderer() {
            @Override
            public void beginRenderBatch(DhApiRenderParam param) {
            }

            @Override
            public void renderBox(IDebugBox box) {
            }

            @Override
            public void endRenderBatch(DhApiRenderParam param) {
            }
        };
    }
}
