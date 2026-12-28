// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.interfaces.render.IDhApiRenderableBoxGroup;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiFogRenderParam;
import com.seibel.distanthorizons.api.methods.events.sharedParameterObjects.DhApiRenderParam;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3d;
import com.seibel.distanthorizons.api.objects.math.DhApiVec3i;
import com.seibel.distanthorizons.api.objects.render.DhApiRenderableBoxGroupShading;
import java.util.Arrays;
import net.chimera.render.ShadowCullingFrustum;
import net.minecraft.world.phys.Vec3;
import org.joml.FrustumIntersection;
import org.joml.Matrix4f;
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
    /** Solids and boxes that ambient occlusion passes over, such as grass and clouds. */
    final LodDraws lateSolid = new LodDraws(1, this::show);
    final LodDraws lateBoxes = new LodDraws(QUADS_PER_BOX);
    /** Whether {@link #solid} and {@link #boxes} get ambient occlusion, before the rest is drawn. */
    private boolean occluded;
    /** What casts shadows, in the view or not: opaque LODs, less what {@link #light} rules out, and water. */
    final LodDraws casters = new LodDraws(1, this::shade);
    final LodDraws waterCasters = new LodDraws(1);
    private float[] origins = new float[1024];
    private int entries;
    private Vec3 camera = Vec3.ZERO;
    /** Where the frame is seen from, relative to the camera, as the view bobs; not finite where from no one point. */
    private final Vector3f seenFrom = new Vector3f();
    /**
     * Whether the draws leave each quad in its place. A pack's bend or Distant Horizons' globe brings tops, bottoms
     * and whole sections into view, but no other sides of anything less than halfway round.
     */
    private boolean placed;
    private final FrustumIntersection view = new FrustumIntersection();
    private float cut;
    private float modelReach;
    /** What lets casters through, and the sides that may face the light; null to draw all of each caster. */
    private ShadowCullingFrustum shadow;
    private int lit;
    DhApiRenderParam param;
    /** Null when Distant Horizons wants none. */
    DhApiFogRenderParam fog;
    /** Whether the player wants the LODs' edges smoothed. */
    boolean smooth;

    void begin(DhApiRenderParam param, Vec3 camera) {
        end();
        this.param = param;
        this.camera = camera;
        Matrix4f clip = LodFrameValues.clip(param.mcProjectionMatrix, param.dhProjectionMatrix,
                param.mcModelViewMatrix);
        // rounding would find a parallel view some point
        if (clip.m03() == 0 && clip.m13() == 0 && clip.m23() == 0) whole();
        else clip.perspectiveOrigin(seenFrom);
    }

    /** Has all of the sections drawn. */
    void whole() {
        seenFrom.set(Float.NaN);
    }

    /**
     * The draws to come leave each quad where it is, and show none nearer to the camera than {@code cut}. More is left
     * out then: tops and bottoms turned away, sections out of the view, and what is all nearer than that.
     *
     * @param clip from the camera's position to clip space
     * @param modelReach how far a block's model may reach beyond its block
     */
    void place(Matrix4f clip, float cut, float modelReach) {
        placed = true;
        // unscaled, as a far plane that is infinitely far has no direction
        view.set(clip, false);
        this.cut = cut;
        this.modelReach = modelReach;
    }

    /** The opaque casters may go without what turns from the light and what {@code shadow} has no use for. */
    void light(ShadowCullingFrustum shadow, int faces) {
        this.shadow = shadow;
        lit = faces;
    }

    /** Gives {@code run} what of a section's buffer may shade the view. */
    private void shade(int section, LodFaces buffer, LodFaces.Run run) {
        if (shadow == null || buffer.models()) {
            run.add(0, buffer.quads());
            return;
        }
        // as in blank
        float west = origins[section * 4] - 1;
        float bottom = origins[section * 4 + 1] - 1;
        float north = origins[section * 4 + 2] - 1;
        // LodCasters cuts by the distance, at any height, unless the player has the LODs' culling off
        if (shadow.shades(west, bottom + buffer.low(), north, west + buffer.width() + 2, bottom + buffer.high() + 2,
                north + buffer.width() + 2)) buffer.towards(lit, run);
    }

    /** Gives {@code run} what may show of a section's buffer. */
    private void show(int section, LodFaces buffer, LodFaces.Run run) {
        if (!seenFrom.isFinite()) {
            run.add(0, buffer.quads());
            return;
        }
        float blank = placed ? blank(section, buffer) : Float.NEGATIVE_INFINITY;
        if (blank == Float.POSITIVE_INFINITY) return;
        buffer.facing(seenFrom.x - origins[section * 4], seenFrom.y - origins[section * 4 + 1],
                seenFrom.z - origins[section * 4 + 2], blank, run);
    }

    /** How far above and below the camera nothing of the buffer shows: infinitely where none does. */
    private float blank(int section, LodFaces buffer) {
        // a quad is a little wider than its columns, and a fluid's up to a block lower than its top
        float margin = 1 + (buffer.models() ? 1 + modelReach : 0);
        float west = origins[section * 4] - margin;
        float bottom = origins[section * 4 + 1] + buffer.low() - margin;
        float north = origins[section * 4 + 2] - margin;
        float east = west + buffer.width() + 2 * margin;
        float top = bottom + buffer.high() - buffer.low() + 2 * margin;
        float south = north + buffer.width() + 2 * margin;
        if (!view.testAab(west, bottom, north, east, top, south)) return Float.POSITIVE_INFINITY;
        float across = Math.max(-west, east);
        float along = Math.max(-north, south);
        float left = cut * cut - across * across - along * along;
        if (left <= 0) return 0;
        float blank = (float) Math.sqrt(left);
        return Math.max(-bottom, top) < blank ? Float.POSITIVE_INFINITY : blank;
    }

    /** Lets go of the level and of ranges that may be freed. */
    void end() {
        solid.clear();
        boxes.clear();
        water.clear();
        lateSolid.clear();
        lateBoxes.clear();
        occluded = false;
        casters.clear();
        waterCasters.clear();
        entries = 0;
        placed = false;
        shadow = null;
        param = null;
        fog = null;
        smooth = false;
    }

    boolean empty() {
        return solid.count() + boxes.count() + water.count() + lateSolid.count() + lateBoxes.count() == 0;
    }

    /** Distant Horizons wants what it asked for so far to get ambient occlusion, and what follows not to. */
    void occlude() {
        occluded = true;
    }

    boolean occluded() {
        return occluded && solid.count() + boxes.count() > 0;
    }

    /** Where solids go now. */
    LodDraws solids() {
        return occluded ? lateSolid : solid;
    }

    LodDraws boxes() {
        return occluded ? lateBoxes : boxes;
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

    Vec3 camera() {
        return camera;
    }

    double cameraHeight() {
        return camera.y;
    }
}
