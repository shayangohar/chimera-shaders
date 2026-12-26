// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render;

import net.chimera.render.DepthFirst.Turn;
import net.chimera.render.shader.GlslCompiler;
import net.chimera.render.vertex.TerrainBounds;
import net.chimera.render.vertex.TerrainFaces;
import net.chimera.testing.GpuCompute;
import net.chimera.testing.GpuDraw;
import net.chimera.testing.HeadlessVulkan;
import net.chimera.testing.HostBuffer;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.lwjgl.BufferUtils;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkMemoryBarrier;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.lwjgl.vulkan.VK10.*;

/** Terrain drawn round the test gives today's picture, whatever earlier frames knew of it. */
final class HiddenTerrainTest {
    private static final int SIZE = 200;
    private static final int SECTIONS = 500;
    private static final int VERTEX = 16;

    /** A section's draws in one layer: quads from a vertex on, and what they reach. */
    private record Draws(int quads, int vertex, long bounds) implements TerrainBatches.Parameters {
        @Override
        public void chimera$draw(TerrainBatches batch, int mask) {
            batch.section(null, mask, quads * 6, -1, vertex, 0);
        }

        @Override
        public void chimera$drawAs(TerrainBatches batch, int mask, int instance) {
            throw new AssertionError();
        }

        @Override
        public boolean chimera$empty() {
            return quads == 0;
        }

        @Override
        public int[] chimera$faceEnds() {
            return null;
        }

        @Override
        public long chimera$bounds() {
            return bounds;
        }

        @Override
        public void chimera$setFaceEnds(int[] ends) {
            throw new AssertionError();
        }

        @Override
        public void chimera$setBounds(long bounds) {
            throw new AssertionError();
        }
    }

    /** Lists of up to {@code room} sections, with the records where the test can read them. */
    private static HiddenLists lists(int room) {
        HiddenLists lists = new HiddenLists();
        lists.begin(MemoryUtil.memAddress(BufferUtils.createByteBuffer(room * HiddenLists.SECTION_BYTES)), room);
        return lists;
    }

    @Test
    void sectionsKeepTheirOrderInEachList() {
        IntBuffer records = BufferUtils.createIntBuffer(4 * HiddenLists.SECTION_BYTES / 4);
        HiddenLists lists = new HiddenLists();
        lists.begin(MemoryUtil.memAddress(records), 4);
        lists.area();
        lists.section("a", true, new Draws(2, 0, 0), new Draws(1, 100, 0), -1, 1, 2, 3);
        lists.section("empty", false, new Draws(0, 0, 0), new Draws(0, 0, 0), -1, 0, 0, 0);
        lists.section("b", false, new Draws(3, 8, 0), null, -1, 4, 5, 6);
        lists.area();
        lists.section("c", false, new Draws(4, 20, 0), new Draws(5, 104, 0), -1, 7, 8, 9);
        assertEquals(3, lists.sections());
        assertEquals("c", lists.owner(2));
        assertEquals(1, lists.count(HiddenLists.FIRST, 0));
        assertEquals(0, lists.count(HiddenLists.FIRST, 1));
        assertEquals(1, lists.count(HiddenLists.REST, 1));
        assertEquals(1, lists.start(HiddenLists.REST, 1));
        assertEquals(1, lists.count(HiddenLists.CUTOUT, 1));
        assertEquals(8, lists.draws(HiddenLists.REST).getInt(12));
        assertEquals(20, lists.draws(HiddenLists.REST).getInt(20 + 12));
        int[] a = new int[9];
        int[] c = new int[9];
        records.get(0, a).get(18, c);
        long whole = TerrainBounds.known(TerrainBounds.NONE);
        assertArrayEquals(new int[]{1, 2, 3, (int) whole, (int) (whole >>> 32), 0, 0, 1 << 31 | 1 << 16 | 1,
                0}, a);
        assertArrayEquals(new int[]{7, 8, 9, (int) whole, (int) (whole >>> 32), 1, 1, 1 << 16 | 1, 2}, c);
        assertEquals(3, lists.count(HiddenLists.WHOLE));
        assertEquals(2, lists.count(HiddenLists.WHOLE, 0));
        assertEquals(2, lists.start(HiddenLists.WHOLE, 1));
    }

    @Test
    void listsGrowPastAnArea() {
        HiddenLists lists = lists(5000);
        for (int i = 0; i < 5000; i++) {
            if (i % 40 == 0) lists.area();
            lists.section(i, i % 3 == 0, new Draws(1, i * 4, 0), null, -1, i, 0, 0);
        }
        assertEquals(5000, lists.sections());
        assertEquals(5000, lists.count(HiddenLists.FIRST) + lists.count(HiddenLists.REST));
        assertEquals(4999, lists.owner(4999));
        assertEquals(4999 * 4, lists.draws(HiddenLists.REST).getInt((lists.count(HiddenLists.REST) - 1) * 20 + 12));
        lists.release();
        assertEquals(0, lists.sections());
    }

    @Test
    void everyDrawIsFoundInItsArea() {
        HiddenLists lists = lists(100);
        List<Integer> areas = new ArrayList<>();
        // areas 0, 3 and 5 have nothing held back
        for (int area = 0; area < 7; area++) {
            lists.area();
            boolean held = area % 3 != 0 && area != 5;
            for (int i = 0; i < 4; i++) lists.section(i, !held, new Draws(1, 0, 0), null, -1, 0, 0, 0);
            if (held) areas.addAll(List.of(area, area, area, area));
        }
        for (int i = 0; i < areas.size(); i++) assertEquals(areas.get(i), lists.areaOf(HiddenLists.REST, i));
        assertEquals(6, lists.areaOf(HiddenLists.FIRST, lists.count(HiddenLists.FIRST) - 1));
    }

    @Test
    void everyTurnDrawsItsList() {
        assertEquals(HiddenLists.FIRST, HiddenTerrain.listOf(Turn.ONLY, true));
        assertEquals(HiddenLists.FIRST, HiddenTerrain.listOf(Turn.DEPTH, true));
        assertEquals(HiddenLists.REST, HiddenTerrain.listOf(Turn.REST, true));
        assertEquals(HiddenLists.WHOLE, HiddenTerrain.listOf(Turn.COLOUR, true));
        for (Turn turn : List.of(Turn.ONLY, Turn.DEPTH, Turn.COLOUR)) {
            assertEquals(HiddenLists.CUTOUT, HiddenTerrain.listOf(turn, false));
        }
        assertEquals(-1, HiddenTerrain.listOf(Turn.REST, false), "it was drawn with the depth");
        // what is checked is what was drawn
        for (boolean opaque : new boolean[] {true, false}) {
            assertEquals(HiddenTerrain.listOf(Turn.COLOUR, opaque), HiddenTerrain.listOf(Turn.CHECK_COLOUR, opaque));
        }
    }

    /** What a frame that is only looked at draws before its test: all of the opaque layer, as today writes it. */
    @Test
    void aFrameThatLeavesNothingOutKeepsTodaysOrder() {
        HiddenLists lists = lists(300);
        TerrainBatches today = TerrainBatches.ofSections(512);
        lists.area();
        for (int i = 0; i < 300; i++) {
            Draws draws = new Draws(i % 5, i * 64, 0);
            lists.section(i, true, draws, new Draws(1, i, 0), -1, i, 0, 0);
            draws.chimera$draw(today, -1);
        }
        assertEquals(today.commands().flip(), lists.draws(HiddenLists.FIRST).flip());
        assertEquals(300, lists.count(HiddenLists.CUTOUT));
        assertEquals(0, lists.count(HiddenLists.REST));
    }

    @Test
    void aSectionDrawsFirstForAWhileAndNotPastACut() {
        HiddenHistory history = new HiddenHistory();
        assertFalse(history.lately(0), "never seen");
        assertFalse(history.known(), "so nothing may be held back yet");
        int seen = history.next();
        assertTrue(history.known());
        assertTrue(history.lately(seen));
        for (int i = 0; i < 15; i++) history.next();
        assertTrue(history.lately(seen));
        history.next();
        assertFalse(history.lately(seen));
        seen = history.next();
        history.forget();
        assertFalse(history.lately(seen), "seen before the cut");
        assertFalse(history.known());
        assertTrue(history.lately(history.next()));
    }

    /** Sections of random quads round a camera, their corners and draws. */
    private static final class Scene implements AutoCloseable {
        static final double[] EYE = {1000.3, 64.7, -2000.1};
        final HostBuffer vertices;
        final HostBuffer indices;
        /** From the block the eye is in. */
        final int[][] corners = new int[SECTIONS][];
        final Draws[][] draws = new Draws[SECTIONS][];

        Scene(HeadlessVulkan.Device gpu, Random random) {
            int quads = SECTIONS * 2 * 12;
            vertices = new HostBuffer(gpu, (long) quads * 4 * VERTEX, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
            indices = new HostBuffer(gpu, 12L * 6 * 4, VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
            for (int i = 0; i < 12 * 6; i++) {
                indices.mapped.putInt(i * 4, i / 6 * 4 + new int[]{0, 1, 2, 0, 2, 3}[i % 6]);
            }
            int next = 0;
            for (int section = 0; section < SECTIONS; section++) {
                // all round the camera, one with the camera inside, and thinner far off
                int[] corner = section == 0 ? new int[]{-8, -8, -8} : new int[]{
                        (random.nextInt(24) - 12) * 16 - 5, (random.nextInt(8) - 4) * 16 - 3,
                        (random.nextInt(24) - 12) * 16 - 9};
                corners[section] = corner;
                draws[section] = new Draws[2];
                for (int layer = 0; layer < 2; layer++) {
                    int count = random.nextInt(7) * 2;
                    TerrainFaces reach = new TerrainFaces();
                    reach.clear(true);
                    int start = next;
                    for (int quad = 0; quad < count; quad += 2) {
                        next = quad(random, corner, reach, start, section, next);
                    }
                    draws[section][layer] = new Draws(count, start, reach.bounds());
                }
            }
        }

        /** Both sides of a quad across the section, coloured by it. */
        private int quad(Random random, int[] corner, TerrainFaces reach, int start, int section, int next) {
            int axis = random.nextInt(3);
            float plane = random.nextFloat() * 16;
            float size = 6 + random.nextFloat() * 10;
            for (int side = 0; side < 2; side++) {
                for (int i = 0; i < 4; i++) {
                    int at = side == 0 ? i : 3 - i;
                    float[] place = new float[3];
                    place[axis] = plane;
                    place[(axis + 1) % 3] = at == 1 || at == 2 ? size : 0;
                    place[(axis + 2) % 3] = at >= 2 ? size : 0;
                    reach.vertex(next - start, place[0], place[1], place[2]);
                    for (int each = 0; each < 3; each++) {
                        double relative = corner[each] - (EYE[each] - Math.floor(EYE[each])) + place[each];
                        vertices.mapped.putFloat(next * VERTEX + each * 4, (float) relative);
                    }
                    vertices.mapped.putInt(next * VERTEX + 12, section + 1);
                    next++;
                }
            }
            return next;
        }

        HiddenLists lists(boolean[] early, HostBuffer records) {
            HiddenLists lists = new HiddenLists();
            lists.begin(MemoryUtil.memAddress(records.mapped), SECTIONS);
            lists.area();
            for (int i = 0; i < SECTIONS; i++) {
                int[] corner = corners[i];
                lists.section(i, early[i], draws[i][0], draws[i][1], -1, (int) Math.floor(EYE[0]) + corner[0],
                        (int) Math.floor(EYE[1]) + corner[1], (int) Math.floor(EYE[2]) + corner[2]);
            }
            return lists;
        }

        @Override
        public void close() {
            vertices.close();
            indices.close();
        }
    }

    @Test
    void theTestLosesNothing() {
        HeadlessVulkan.assumeEnabled();
        Random random = new Random(5);
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera hidden terrain test",
                VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT);
             Renderer renderer = new Renderer(gpu); Scene scene = new Scene(gpu, random)) {
            int skipped = 0;
            for (int pose = 0; pose < 12; pose++) {
                boolean glRows = pose % 2 == 1;
                Matrix4f clip = new Matrix4f().perspective(1.2f, 1, 0.05f, 1000, true)
                        .rotateX((float) Math.sin(pose)).rotateY(pose * 0.7f)
                        .translate(random.nextFloat() * 6 - 3, random.nextFloat() * 6 - 3, random.nextFloat() * 6 - 3);
                boolean[] all = new boolean[SECTIONS];
                Arrays.fill(all, true);
                int[] today = renderer.draw(scene, all, clip, glRows, Way.TODAY);
                boolean[] seen = renderer.seen();
                boolean[] visible = new boolean[SECTIONS];
                for (int id : today) if (id != 0) visible[id - 1] = true;
                int quads = 0;
                for (int i = 0; i < SECTIONS; i++) {
                    assertTrue(seen[i] || !visible[i], "section " + i + " shows, but the test missed it");
                    if (seen[i]) continue;
                    skipped++;
                    quads += scene.draws[i][0].quads + scene.draws[i][1].quads;
                }
                assertEquals(quads * 6, renderer.found.mapped.getInt(12), "the indices of what is hidden");
                boolean[] wrong = new boolean[SECTIONS];
                boolean[] mixed = new boolean[SECTIONS];
                for (int i = 0; i < SECTIONS; i++) {
                    wrong[i] = !seen[i];
                    mixed[i] = random.nextBoolean();
                }
                for (boolean[] known : List.of(all, seen, wrong, mixed, new boolean[SECTIONS])) {
                    assertArrayEquals(today, renderer.draw(scene, known, clip, glRows, Way.HIDDEN));
                    assertArrayEquals(today, renderer.draw(scene, known, clip, glRows, Way.DEPTH_FIRST));
                }
            }
            assertTrue(skipped > 12 * SECTIONS / 10, "only " + skipped + " skipped");
        }
    }

    /** While a pack's program is measured the test may look anywhere, and nothing may go for what it finds. */
    @Test
    void aFrameThatLeavesNothingOutShowsBothLayersWhateverIsFound() {
        HeadlessVulkan.assumeEnabled();
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera hidden terrain test",
                VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT);
             Renderer renderer = new Renderer(gpu); Scene scene = new Scene(gpu, new Random(9))) {
            Matrix4f clip = new Matrix4f().perspective(1.2f, 1, 0.05f, 1000, true).rotateY(0.4f);
            Matrix4f elsewhere = new Matrix4f().translation(500, 0, 0).mul(clip);
            boolean[] all = new boolean[SECTIONS];
            Arrays.fill(all, true);
            int[] today = renderer.draw(scene, all, clip, clip, false, Way.TODAY);
            renderer.culls = false;
            for (Way way : List.of(Way.HIDDEN, Way.DEPTH_FIRST)) {
                assertArrayEquals(today, renderer.draw(scene, all, clip, elsewhere, false, way), way.toString());
                assertTrue(renderer.found.mapped.getInt(12) > 0, "something is found hidden");
            }
        }
    }

    /** By rounding, a section whose depth is drawn may be found hidden: without its colours it would be a hole. */
    @Test
    void whatDrewItsDepthGetsItsColoursThoughFoundHidden() {
        HeadlessVulkan.assumeEnabled();
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera hidden terrain test",
                VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT);
             Renderer renderer = new Renderer(gpu); Scene scene = new Scene(gpu, new Random(9))) {
            Matrix4f clip = new Matrix4f().perspective(1.2f, 1, 0.05f, 1000, true).rotateY(0.4f);
            // the test looks for the sections beside the screen, so all but those round the eye are found hidden
            Matrix4f elsewhere = new Matrix4f().translation(500, 0, 0).mul(clip);
            boolean[] all = new boolean[SECTIONS];
            Arrays.fill(all, true);
            int[] opaque = renderer.draw(scene, all, clip, clip, false, Way.TODAY_OPAQUE);
            int[] drawn = renderer.draw(scene, all, clip, elsewhere, false, Way.DEPTH_FIRST);
            boolean[] seen = renderer.seen();
            int foundHidden = 0;
            for (int i = 0; i < drawn.length; i++) {
                if (opaque[i] != 0 && !seen[opaque[i] - 1]) foundHidden++;
                // only a section that was seen has its cutout layer to put before the opaque one
                assertTrue(drawn[i] == opaque[i] || drawn[i] != 0 && seen[drawn[i] - 1], "a hole at pixel " + i);
            }
            assertTrue(foundHidden > SIZE * SIZE / 10, "only " + foundHidden + " pixels of what is found hidden");
        }
    }

    /** A section on the edge flips with the jitter; the order things draw in must not, or equal depths flicker. */
    @Test
    void aStillCameraSettlesUnderJitter() {
        HeadlessVulkan.assumeEnabled();
        Random random = new Random(11);
        try (HeadlessVulkan.Device gpu = new HeadlessVulkan.Device("Chimera hidden terrain test",
                VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT);
             Renderer renderer = new Renderer(gpu); Scene scene = new Scene(gpu, random)) {
            Matrix4f still = new Matrix4f().perspective(1.2f, 1, 0.05f, 1000, true).rotateY(0.4f);
            HiddenHistory history = new HiddenHistory();
            int[] lastSeen = new int[SECTIONS];
            boolean[] settled = null;
            boolean[] before = null;
            int flips = 0;
            for (int frame = 0; frame < 80; frame++) {
                boolean[] first = new boolean[SECTIONS];
                for (int i = 0; i < SECTIONS; i++) first[i] = history.lately(lastSeen[i]);
                if (frame == 40) settled = first;
                if (frame > 40) assertArrayEquals(settled, first, "frame " + frame);
                Matrix4f jittered = new Matrix4f().translation((frame % 8 - 3.5f) / 4 / SIZE,
                        (frame * 3 % 8 - 3.5f) / 4 / SIZE, 0).mul(still);
                // the box test knows nothing of the jitter
                renderer.draw(scene, first, jittered, still, false, Way.HIDDEN);
                boolean[] seen = renderer.seen();
                int now = history.next();
                for (int i = 0; i < SECTIONS; i++) {
                    if (seen[i]) lastSeen[i] = now;
                    if (before != null && before[i] != seen[i]) flips++;
                }
                before = seen;
            }
            assertTrue(flips > 0, "no section was on the edge");
        }
    }

    private enum Way {
        TODAY,
        TODAY_OPAQUE,
        /** What is known first, then what the test finds. */
        HIDDEN,
        /** The same for the depth alone, then the colours where they are at that depth. */
        DEPTH_FIRST
    }

    /** Draws a scene plainly, or round the test, through the shaders and records the game uses. */
    private static final class Renderer implements AutoCloseable {
        private static final int ROOM = 1 << 16;
        private final HeadlessVulkan.Device gpu;
        private final List<AutoCloseable> owned = new ArrayList<>();
        private final GpuDraw target;
        private final GpuDraw.Pipeline pipeline;
        private final GpuDraw.Pipeline depthAlone;
        private final GpuDraw.Pipeline coloursAlone;
        private final GpuDraw.Layer layer;
        private final GpuCompute pyramid;
        private final GpuCompute test;
        private final HostBuffer view;
        private final HostBuffer commands;
        private final HostBuffer whole;
        private final HostBuffer sections;
        private final HostBuffer found;
        private HiddenLists lists;
        /** As in a frame that leaves something out. */
        private boolean culls = true;
        private final HostBuffer pyramidValues;
        private final HostBuffer testValues;

        Renderer(HeadlessVulkan.Device gpu) {
            this.gpu = gpu;
            target = own(new GpuDraw(gpu, SIZE, SIZE));
            layer = target.layer();
            ByteBuffer vertex = compile("""
                    #version 460
                    layout(location = 0) in vec3 position;
                    layout(location = 1) in vec4 colour;
                    layout(location = 0) out vec4 tint;
                    layout(binding = 0) uniform View { mat4 clip; };
                    void main() { tint = colour; gl_Position = clip * vec4(position, 1.0); }
                    """, Shaderc.shaderc_glsl_vertex_shader);
            ByteBuffer fragment = compile("""
                    #version 460
                    layout(location = 0) in vec4 tint;
                    layout(location = 0) out vec4 colour;
                    void main() { colour = tint; }
                    """, Shaderc.shaderc_glsl_fragment_shader);
            pipeline = pipeline(vertex, fragment);
            target.depthTest(VK_COMPARE_OP_LESS_OR_EQUAL, false);
            depthAlone = pipeline(vertex, fragment);
            target.depthTest(VK_COMPARE_OP_EQUAL, true);
            coloursAlone = pipeline(vertex, fragment);
            MemoryUtil.memFree(vertex);
            MemoryUtil.memFree(fragment);
            int storage = VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
            int uniform = VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
            view = own(new HostBuffer(gpu, 64, uniform));
            commands = own(new HostBuffer(gpu, ROOM, storage | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT));
            whole = own(new HostBuffer(gpu, ROOM, storage | VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT));
            sections = own(new HostBuffer(gpu, ROOM, storage));
            found = own(new HostBuffer(gpu, ROOM, storage));
            HostBuffer farthest = own(new HostBuffer(gpu, ROOM, storage));
            pyramidValues = own(new HostBuffer(gpu, 64, uniform));
            testValues = own(new HostBuffer(gpu, HiddenTest.TEST_VALUES, uniform));
            for (GpuDraw.Pipeline each : List.of(pipeline, depthAlone, coloursAlone)) {
                each.descriptors.writeBuffer(0, view);
            }
            pyramid = compute("pyramid", VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
            pyramid.writeImage(0, layer.depth, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
            pyramid.writeBuffer(1, farthest);
            pyramid.writeBuffer(2, pyramidValues);
            test = compute("test", VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,
                    VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
            test.writeBuffer(0, sections);
            test.writeBuffer(1, farthest);
            test.writeBuffer(2, commands);
            test.writeBuffer(3, found);
            test.writeBuffer(4, whole);
            test.writeBuffer(5, testValues);
        }

        private GpuDraw.Pipeline pipeline(ByteBuffer vertex, ByteBuffer fragment) {
            return target.pipeline(vertex, fragment, VERTEX, new int[]{VK_FORMAT_R32G32B32_SFLOAT,
                    VK_FORMAT_R8G8B8A8_UNORM}, new int[]{0, 12}, false, VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER);
        }

        private <T extends AutoCloseable> T own(T resource) {
            owned.add(resource);
            return resource;
        }

        private GpuCompute compute(String name, int... types) {
            ByteBuffer code = compile(HiddenTest.source(name), Shaderc.shaderc_glsl_compute_shader);
            GpuCompute compute = own(new GpuCompute(gpu, code, types));
            MemoryUtil.memFree(code);
            return compute;
        }

        private static ByteBuffer compile(String source, int kind) {
            return GlslCompiler.compile("hidden", source, kind, GlslCompiler.Settings.PLAIN);
        }

        /** Each pixel's section, counted from 1. */
        int[] draw(Scene scene, boolean[] early, Matrix4f clip, boolean glRows, Way way) {
            return draw(scene, early, clip, clip, glRows, way);
        }

        /** The same, drawn in the clip space {@code drawn} and tested in {@code clip}. */
        int[] draw(Scene scene, boolean[] early, Matrix4f drawn, Matrix4f clip, boolean glRows, Way way) {
            lists = scene.lists(early, sections);
            // the target draws rows top-down, so bottom-up ones take a mirrored view
            new Matrix4f().scaling(1, glRows ? -1 : 1, 1).mul(drawn).get(0, view.mapped);
            int rest = lists.count(HiddenLists.FIRST);
            int cutout = rest + lists.count(HiddenLists.REST);
            int count = cutout + lists.count(HiddenLists.CUTOUT);
            commands.mapped.clear();
            for (int list : new int[]{HiddenLists.FIRST, HiddenLists.REST, HiddenLists.CUTOUT}) {
                commands.mapped.put(lists.draws(list).duplicate().flip());
            }
            commands.mapped.clear();
            MemoryUtil.memSet(MemoryUtil.memAddress(found.mapped), 0, HiddenTest.FOUND_COUNTS);
            int[] squares = HiddenTest.squares(SIZE, SIZE);
            HiddenTest.writePyramid(pyramidValues.mapped, squares, SIZE, SIZE);
            HiddenTest.writePyramid(testValues.mapped, squares, SIZE, SIZE);
            HiddenTest.writeView(testValues.mapped, new HiddenTest.View(clip, Scene.EYE[0], Scene.EYE[1], Scene.EYE[2],
                    glRows, HiddenTest.MARGIN, way == Way.DEPTH_FIRST, culls), SIZE, SIZE);
            HiddenTest.writeLists(testValues.mapped, lists.sections(), rest, cutout);
            try (MemoryStack stack = MemoryStack.stackPush();
                 HostBuffer pixels = new HostBuffer(gpu, SIZE * SIZE * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
                VkCommandBuffer command = gpu.begin();
                target.begin(stack, command, 0, 0, 0, 1);
                target.end(command);
                target.resume(stack, command, layer, true);
                int first = way == Way.TODAY ? count : way == Way.TODAY_OPAQUE ? cutout : rest;
                GpuDraw.Pipeline before = way == Way.DEPTH_FIRST ? depthAlone : pipeline;
                before.drawIndirect(stack, command, scene.vertices, scene.indices, commands, 0, first);
                target.end(command);
                everything(stack, command);
                pyramid.dispatch(command, (SIZE + 63) / 64, (SIZE + 63) / 64);
                everything(stack, command);
                test.dispatch(command, (lists.sections() + 63) / 64, 1);
                everything(stack, command);
                target.resume(stack, command, layer, false);
                if (way == Way.HIDDEN) {
                    pipeline.drawIndirect(stack, command, scene.vertices, scene.indices, commands, rest, count - rest);
                } else if (way == Way.DEPTH_FIRST) {
                    depthAlone.drawIndirect(stack, command, scene.vertices, scene.indices, commands, rest,
                            cutout - rest);
                    coloursAlone.drawIndirect(stack, command, scene.vertices, scene.indices, whole, 0, cutout);
                    // the cutout layer goes depth first on its own
                    for (GpuDraw.Pipeline each : List.of(depthAlone, coloursAlone)) {
                        each.drawIndirect(stack, command, scene.vertices, scene.indices, commands, cutout,
                                count - cutout);
                    }
                }
                target.end(command);
                vkCmdCopyImageToBuffer(command, target.colour.image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,
                        pixels.buffer, target.colour.region(stack));
                everything(stack, command);
                gpu.submitAndWait(stack);
                int[] result = new int[SIZE * SIZE];
                pixels.mapped.asIntBuffer().get(result);
                for (int i = 0; i < result.length; i++) result[i] &= 0xFFFF;
                return result;
            }
        }

        /** What the last test saw of each of the scene's sections; those with no draws were not tested. */
        boolean[] seen() {
            boolean[] result = new boolean[SECTIONS];
            int count = found.mapped.getInt(0);
            for (int i = 0; i < count; i++) {
                int section = (int) lists.owner(found.mapped.getInt(HiddenTest.FOUND_COUNTS + i * 4));
                assertFalse(result[section], "told twice");
                result[section] = true;
            }
            return result;
        }

        private static void everything(MemoryStack stack, VkCommandBuffer command) {
            vkCmdPipelineBarrier(command, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                    VK_PIPELINE_STAGE_ALL_COMMANDS_BIT | VK_PIPELINE_STAGE_HOST_BIT, 0,
                    VkMemoryBarrier.calloc(1, stack).sType$Default().srcAccessMask(VK_ACCESS_MEMORY_WRITE_BIT)
                            .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT), null, null);
        }

        @Override
        public void close() {
            for (int i = owned.size() - 1; i >= 0; i--) {
                try {
                    owned.get(i).close();
                } catch (Exception failure) {
                    throw new AssertionError(failure);
                }
            }
        }
    }
}
