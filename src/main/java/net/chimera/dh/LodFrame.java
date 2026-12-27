// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiFogRenderParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3d;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBoxGroupShading;
import java.util.Arrays;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

/** What Distant Horizons asks to have drawn in one of its passes, gathered so that all of it can be drawn at once. */
final class LodFrame {
    static final int ORIGIN_BYTES = 16;
    static final int QUADS_PER_BOX = 6;

    /** Near to far, without what is turned away. */
    final LodDraws solid = new LodDraws(1, this::show);
    /** Clouds, beacon beams and other boxes, in the order they came. */
    final LodDraws boxes = new LodDraws(QUADS_PER_BOX);
    /** Near to far as well, to be drawn the other way round. */
    final LodDraws water = new LodDraws(1, this::show);
    private float[] origins = new float[1024];
    private int entries;
    private Vec3 camera = Vec3.ZERO;
    /** Where the frame is seen from, relative to the camera, as the view bobs; not finite where from no one point. */
    private final Vector3f seenFrom = new Vector3f();
    DhApiRenderParam param;
    /** Null when Distant Horizons wants none. */
    DhApiFogRenderParam fog;

    void begin(DhApiRenderParam param, Vec3 camera) {
        end();
        this.param = param;
        this.camera = camera;
        LodFrameValues.clip(param.mcProjectionMatrix, param.dhProjectionMatrix, param.mcModelViewMatrix)
                .perspectiveOrigin(seenFrom);
    }

    /** Has all of the sections drawn. */
    void whole() {
        seenFrom.set(Float.NaN);
    }

    /** Gives {@code run} what may show of a section's buffer. */
    private void show(int section, LodFaces buffer, LodFaces.Run run) {
        if (!seenFrom.isFinite()) {
            run.add(0, buffer.quads());
            return;
        }
        buffer.facing(seenFrom.x - origins[section * 4], seenFrom.z - origins[section * 4 + 2], run);
    }

    /** Lets go of the level and of ranges that may be freed. */
    void end() {
        solid.clear();
        boxes.clear();
        water.clear();
        entries = 0;
        param = null;
        fog = null;
    }

    boolean empty() {
        return solid.count() + boxes.count() + water.count() == 0;
    }

    /** Where a section lies; the number its draws name it by. */
    int section(DhApiVec3i corner) {
        return entry((float) (corner.x - camera.x), (float) (corner.y - camera.y), (float) (corner.z - camera.z), 0);
    }

    /** The same for a group of boxes, which has its light and its faces' shades after it ({@code boxes.vsh}). */
    int group(IDhApiRenderableBoxGroup group, DhApiVec3d base) {
        DhApiVec3d origin = group.getOriginBlockPos();
        int first = entry((float) (origin.x + base.x - camera.x), (float) (origin.y + base.y - camera.y),
                (float) (origin.z + base.z - camera.z), group.getBlockLight() | group.getSkyLight() << 4);
        DhApiRenderableBoxGroupShading shading = group.getShading();
        if (shading == null) shading = DhApiRenderableBoxGroupShading.getUnshaded();
        entry(shading.bottom, shading.top, shading.north, shading.south);
        entry(shading.west, shading.east, 0, 0);
        return first;
    }

    private int entry(float x, float y, float z, float w) {
        if (entries * 4 == origins.length) origins = Arrays.copyOf(origins, origins.length * 2);
        origins[entries * 4] = x;
        origins[entries * 4 + 1] = y;
        origins[entries * 4 + 2] = z;
        origins[entries * 4 + 3] = w;
        return entries++;
    }

    int originBytes() {
        return entries * ORIGIN_BYTES;
    }

    void writeOrigins(long to) {
        MemoryUtil.memFloatBuffer(to, entries * 4).put(origins, 0, entries * 4);
    }

    double cameraHeight() {
        return camera.y;
    }
}
