// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.sable;

import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.vulkanmod.render.chunk.ChunkArea;
import net.vulkanmod.render.chunk.WorldRenderer;
import net.vulkanmod.render.chunk.buffer.DrawBuffers;
import net.vulkanmod.render.chunk.buffer.UploadManager;
import net.vulkanmod.render.chunk.build.RenderRegion;
import net.vulkanmod.render.chunk.build.RenderRegionBuilder;
import net.vulkanmod.render.chunk.build.TaskDispatcher;
import net.vulkanmod.render.chunk.build.UploadBuffer;
import net.vulkanmod.render.chunk.build.task.BuildTask;
import net.vulkanmod.render.chunk.build.task.ChunkTask;
import net.vulkanmod.render.chunk.build.task.CompileResult;
import net.vulkanmod.render.chunk.build.task.CompiledSection;
import net.vulkanmod.render.chunk.build.task.SortTransparencyTask;
import net.vulkanmod.render.chunk.build.thread.BuilderResources;
import net.vulkanmod.render.vertex.TerrainRenderType;
import org.joml.Vector3dc;
import org.joml.Vector3i;

/**
 * Meshes ships' sections on VulkanMod's chunk builders and keeps every ship's meshes in one set of buffers, since
 * VulkanMod's reserve megabytes each. Finished meshes come here instead of into the world's upload queue, where ships
 * would wait behind loading chunks. Render thread only, but for {@link #finished}.
 */
final class ShipBuilds {
    /** What a frame may spend taking up finished meshes. */
    private static final long UPLOAD_NANOS = 2_000_000;
    /** What a frame may spend reading blocks for builds. */
    private static final long READ_NANOS = 2_000_000;
    /** What a frame may spend building the meshes of new ships itself, so that they show at once. */
    private static final long FIRST_NANOS = 8_000_000;
    /** How many sections a frame may have sorted, as VulkanMod's own terrain. */
    private static final int SORTS = 15;
    private final Queue<CompileResult> finished = new ConcurrentLinkedQueue<>();
    private ChunkArea pool;
    /** For builds on the render thread. */
    private BuilderResources own;
    private long readFor;
    private long builtFor;

    /** The buffers every ship's meshes lie in, as VulkanMod's sections name theirs. */
    ChunkArea pool() {
        if (pool == null) pool = new ChunkArea(-1, new Vector3i(), 0);
        return pool;
    }

    void beginFrame() {
        readFor = 0;
        builtFor = 0;
    }

    /** Takes a finished build from any thread. */
    void finished(CompileResult result) {
        finished.add(result);
    }

    /** Has {@code data}'s changed sections built, a new ship's here and now while the frame has time. */
    void build(ShipRenderData data, Vector3dc camera) {
        RenderRegionBuilder regions = null;
        TaskDispatcher builders = WorldRenderer.getInstance().getTaskDispatcher();
        boolean first = !data.shown();
        boolean here = false;
        for (ShipSection section : data.sections()) {
            if (!section.due()) continue;
            boolean now = first && builtFor <= FIRST_NANOS;
            if (!now && (readFor > READ_NANOS || !builders.hasTaskCapacity())) break;
            long start = System.nanoTime();
            if (regions == null) {
                // a fresh one each time, as nothing tells it of a ship's changes
                regions = new RenderRegionBuilder();
                data.aim(camera);
            }
            RenderRegion region = regions.createRegion(data.getSubLevel().getLevel(), section.xOffset >> 4,
                    section.yOffset >> 4, section.zOffset >> 4);
            if (region == null) {
                empty(section);
            } else {
                ((ShipRegion) region).chimera$onShip();
                BuildTask task = ChunkTask.createBuildTask(section, region, true, section.begin());
                section.building(task);
                if (now) {
                    buildHere(task);
                    builtFor += System.nanoTime() - start;
                    here = true;
                    continue;
                }
                if (!builders.schedule(task)) {
                    // the builders are stopping
                    section.ended(true);
                    break;
                }
            }
            readFor += System.nanoTime() - start;
        }
        if (here) {
            upload(true);
            UploadManager.INSTANCE.submitUploads();
        }
    }

    /** Has the see-through faces of the nearest of {@code sections}, nearest first, ordered for the camera. */
    void sort(List<ShipSection> sections) {
        int sorted = 0;
        for (ShipSection section : sections) {
            SortTransparencyTask task = section.sort();
            if (task == null) continue;
            if (!WorldRenderer.getInstance().getTaskDispatcher().schedule(task)) {
                section.unsorted();
                return;
            }
            if (++sorted == SORTS) return;
        }
    }

    /** Runs {@code task} as a builder thread would, down to dropping a section some block's model fails in. */
    private void buildHere(BuildTask task) {
        if (own == null) own = new BuilderResources();
        task.markStarted();
        try {
            task.runTask(own);
        } catch (VirtualMachineError failure) {
            throw failure;
        } catch (Throwable failure) {
            own.clear();
            Ships.LOGGER.debug("[chimera] ships: a section did not build", failure);
            task.recoverFromFailure();
        }
    }

    /** A section of nothing but air. */
    private void empty(ShipSection section) {
        long revision = section.begin();
        clear(section);
        section.setCompiledSection(new CompiledSection(), revision);
        section.setCompletelyEmpty(true);
        section.setContainsBlockEntities(false);
    }

    /** Takes finished meshes into the buffers: {@code all} of them, or what the frame has time for. */
    void upload(boolean all) {
        long start = System.nanoTime();
        CompileResult result;
        while ((result = finished.poll()) != null) {
            upload(result);
            if (!all && System.nanoTime() - start > UPLOAD_NANOS) return;
        }
    }

    private void upload(CompileResult result) {
        ShipSection section = (ShipSection) result.renderSection;
        try {
            if (!result.matchesCurrentSection()) return;
            DrawBuffers buffers = pool().getDrawBuffers();
            if (!result.fullUpdate) {
                UploadBuffer order = result.renderedLayers.remove(TerrainRenderType.TRANSLUCENT);
                buffers.commitPartialUpdate(section,
                        buffers.stageUpload(section, order, TerrainRenderType.TRANSLUCENT, false));
                return;
            }
            for (TerrainRenderType type : TerrainRenderType.VALUES) {
                UploadBuffer mesh = result.renderedLayers.remove(type);
                if (mesh != null) result.stagedLayers.put(type, buffers.stageUpload(section, mesh, type, true));
            }
            buffers.commitFullUpdate(section, result.stagedLayers);
            result.updateSection();
            section.ended(false);
        } finally {
            // levitite's overlay too, which has a mesh of its own that nothing draws yet
            result.releaseBuffers();
        }
    }

    /** Gives back what {@code section} holds, for good. */
    void release(ShipSection section) {
        section.restart();
        clear(section);
    }

    private void clear(ShipSection section) {
        pool().getDrawBuffers().commitFullUpdate(section, Map.of());
        section.updateGlobalBlockEntities(Set.of());
    }

    /** Starts over with new buffers, as VulkanMod does when the terrain vertex or the level changes. */
    void reset(Iterable<ShipRenderData> ships) {
        for (CompileResult result; (result = finished.poll()) != null; ) result.releaseBuffers();
        if (own != null) own.close();
        own = null;
        ChunkArea old = pool;
        pool = null;
        for (ShipRenderData ship : ships) {
            for (ShipSection section : ship.sections()) {
                section.restart();
                for (TerrainRenderType type : TerrainRenderType.VALUES) {
                    // an offset into the old buffers would free another section's place in the new ones
                    if (old != null) section.getDrawParameters(type).reset(old, type);
                }
                section.setChunkArea(pool());
            }
        }
        if (old != null) old.releaseBuffers();
    }
}
