// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;
import java.nio.ByteBuffer;

/** One of a section's buffers. Distant Horizons uploads and closes it on the render thread. */
final class LodBuffer implements IDhApiVertexBufferWrapper {
    private final LodEngine engine;
    private LodPages.Range range;
    private int vertices;
    private boolean closed;

    LodBuffer(LodEngine engine) {
        this.engine = engine;
    }

    /** An exception here would have Distant Horizons build the section again for ever. */
    @Override
    public void uploadVertexBuffer(ByteBuffer quads, int vertexCount) {
        // an upload can be queued behind its section's close, and nothing would free it then
        if (closed) return;
        release();
        range = engine.store(quads);
        vertices = range == null ? 0 : vertexCount;
    }

    /** Only asked for on macOS; draws share VulkanMod's index buffer. */
    @Override
    public void uploadIndexBuffer(ByteBuffer indices, int vertexCount) {
    }

    @Override
    public int getVertexCount() {
        return vertices;
    }

    /** Null while there is nothing to draw. */
    LodPages.Range range() {
        return range;
    }

    @Override
    public void close() {
        closed = true;
        release();
    }

    private void release() {
        if (range != null) engine.free(range);
        range = null;
        vertices = 0;
    }
}
