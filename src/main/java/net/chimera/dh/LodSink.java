// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import net.chimera.render.GrownBuffer;
import net.vulkanmod.vulkan.Drawer;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.shader.GraphicsPipeline;
import net.vulkanmod.vulkan.shader.descriptor.UBO;
import org.lwjgl.vulkan.VkCommandBuffer;

import java.util.List;

import static org.lwjgl.vulkan.VK10.vkCmdDrawIndexed;

/** Records draws with one pipeline, which reads Distant Horizons' records as storage buffers. */
final class LodSink implements LodDraws.Sink {
    private static final int INDICES_PER_QUAD = 6;
    private static final int VERTICES_PER_QUAD = 4;

    private final VkCommandBuffer commands = Renderer.getCommandBuffer();
    private final GraphicsPipeline pipeline;
    private final List<UBO> records;
    private final GrownBuffer models;
    private final GrownBuffer origins;
    private final int quads;
    private boolean bound;

    /**
     * @param records the pipeline's descriptors of the records, block models and origins
     * @param quads how many quads a record makes
     */
    LodSink(GraphicsPipeline pipeline, List<UBO> records, GrownBuffer models, GrownBuffer origins, int quads) {
        this.pipeline = pipeline;
        this.records = records;
        this.models = models;
        this.origins = origins;
        this.quads = quads;
    }

    @Override
    public void page(LodPages.Page page) {
        Renderer renderer = Renderer.getInstance();
        if (!bound) {
            renderer.bindGraphicsPipeline(pipeline);
            Drawer drawer = Renderer.getDrawer();
            drawer.bindIndexBuffer(commands, drawer.getQuadsIndexBuffer().getIndexBuffer());
        }
        bound = true;
        records.get(0).setUniformBuffer(((LodMemory.BufferPage) page).buffer);
        records.get(1).setUniformBuffer(models.buffer());
        records.get(2).setUniformBuffer(origins.buffer());
        renderer.uploadAndBindUBOs(pipeline);
    }

    @Override
    public void draw(int first, int count, int section) {
        vkCmdDrawIndexed(commands, count * quads * INDICES_PER_QUAD, 1, 0, first * quads * VERTICES_PER_QUAD, section);
    }
}
