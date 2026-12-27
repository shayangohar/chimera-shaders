// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3d;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBox;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * A group's boxes, such as a cloud layer's or the beacon beams, each in the 32 bytes a LOD quad has, so that they lie
 * in the same pages. A worker writes them and the render thread uploads them, taking turns by the state.
 */
final class LodBoxBuffer implements IDhApiGenericObjectVertexBufferContainer {
    static final int BOX_BYTES = LodPages.QUAD_BYTES;
    /** How long to wait after there was no room. */
    private static final int RETRY_TICKS = 200;

    private final LodEngine engine;
    private volatile EState state = EState.NEW;
    private volatile ByteBuffer written;
    private DhApiVec3d writtenFrom;
    /** Where the uploaded boxes' coordinates count from, which keeps them small in any part of the world. */
    private DhApiVec3d base = new DhApiVec3d();
    private LodPages.Range range;
    /** The engine's tick when the boxes were last of use. */
    private int used;
    /** Uploaded, but given back or without room, from which tick on they are to be built again. */
    private boolean missing;
    private int missedUntil;

    LodBoxBuffer(LodEngine engine) {
        this.engine = engine;
    }

    /** On one of Distant Horizons' threads. */
    @Override
    public void updateCpuSideVertexData(List<DhApiRenderableBox> boxes) {
        ByteBuffer data = ByteBuffer.allocateDirect(boxes.size() * BOX_BYTES).order(ByteOrder.nativeOrder());
        DhApiVec3d from = boxes.isEmpty() ? new DhApiVec3d() : boxes.get(0).minPos;
        writtenFrom = new DhApiVec3d(from.x, from.y, from.z);
        for (DhApiRenderableBox box : boxes) put(data, box, writtenFrom);
        written = data.flip();
    }

    static void put(ByteBuffer data, DhApiRenderableBox box, DhApiVec3d base) {
        data.putFloat((float) (box.minPos.x - base.x)).putFloat((float) (box.minPos.y - base.y))
                .putFloat((float) (box.minPos.z - base.z));
        data.putInt(box.color.getRed() | box.color.getGreen() << 8 | box.color.getBlue() << 16
                | box.color.getAlpha() << 24);
        data.putFloat((float) (box.maxPos.x - box.minPos.x)).putFloat((float) (box.maxPos.y - box.minPos.y))
                .putFloat((float) (box.maxPos.z - box.minPos.z));
        data.putInt(box.material);
    }

    @Override
    public void uploadDataToGpu() {
        release();
        missing = false;
        ByteBuffer data = written;
        written = null;
        // half a million boxes are a mistake
        if (data == null || !data.hasRemaining() || data.remaining() > LodPages.STAGING_BYTES) return;
        range = engine.store(data, this);
        base = writtenFrom;
        used = engine.ticks();
        missing = range == null;
        missedUntil = used + RETRY_TICKS;
    }

    @Override
    public EState getState() {
        return state;
    }

    @Override
    public void setState(EState state) {
        this.state = state;
    }

    /** What to draw now, or null. */
    LodPages.Range drawn() {
        used = engine.ticks();
        return range;
    }

    /** Whether to have the boxes built again; only the first to ask is told. */
    boolean takeMissing() {
        if (!missing || engine.ticks() < missedUntil) return false;
        missing = false;
        return true;
    }

    /** Gives the boxes back after {@code ticks} without use; whether there are none left. */
    boolean unused(int ticks) {
        if (range == null) return true;
        if (engine.ticks() - used < ticks) return false;
        release();
        missing = true;
        missedUntil = 0;
        return true;
    }

    DhApiVec3d base() {
        return base;
    }

    @Override
    public void close() {
        written = null;
        release();
    }

    private void release() {
        if (range != null) engine.free(range);
        range = null;
    }
}
