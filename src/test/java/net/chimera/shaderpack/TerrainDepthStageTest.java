// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.render.shader.HostPipelineLayout;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class TerrainDepthStageTest {
    private static final String VERTEX = """
            #version 450
            layout(location = 0) in vec3 position;
            layout(location = 0) out vec2 uv;
            void main() {
                uv = position.xy;
                gl_Position = vec4(position, 1.0);
            }
            """;
    private static final String FRAGMENT = """
            #version 450
            layout(location = 0) in vec2 uv;
            layout(set = 0, binding = 1) uniform sampler2D atlas;
            layout(set = 0, binding = 2) uniform sampler2D noise;
            layout(set = 0, binding = 3, std430) buffer Data { uint count; } data;
            layout(location = 0) out vec4 first;
            layout(location = 1) out uvec2 second;
            void main() {
                first = texture(atlas, uv);
                if (first.a < 0.1) discard;
                second = uvec2(texture(noise, uv).xy * 9.0);
                //effect
            }
            """;

    private static String depth(String vertex, String fragment, BetweenStages between, PackBlendPlan.Mode... blends) {
        return TerrainDepthStage.of(vertex, fragment, between, blends, TerrainDepthStageTest::compile);
    }

    private static byte[] compile(String source, int stage) {
        return HostPipelineLayout.packModule("terrain depth test", source, stage);
    }

    private static String refusal(String vertex, String fragment, BetweenStages between,
                                  PackBlendPlan.Mode... blends) {
        return assertThrows(TerrainDepthStage.Refusal.class, () -> depth(vertex, fragment, between, blends))
                .getMessage();
    }

    /** What refuses {@link #FRAGMENT} once its main also runs {@code statement}. */
    private static String refusal(String statement) {
        return refusal(VERTEX, FRAGMENT.replace("//effect", statement), BetweenStages.NONE);
    }

    @Test
    void keepsWhatDiscardsAndLosesTheOutputs() {
        String depth = depth(VERTEX, FRAGMENT, BetweenStages.NONE);
        assertFalse(depth.contains(" out "), depth);
        assertTrue(depth.contains("if (first.a < 0.1) discard;"), depth);
        byte[] module = compile(depth, PackDevice.STAGE_FRAGMENT);
        assertEquals(0, SpirvOutputWrites.writtenLocations(ByteBuffer.wrap(module).order(ByteOrder.nativeOrder())));
        assertTrue(module.length < compile(FRAGMENT, PackDevice.STAGE_FRAGMENT).length, "nothing was dropped");
    }

    @Test
    void refusesWhatDependsOnHowOftenItRuns() {
        assertEquals("its fragment stage uses atomics", refusal("atomicAdd(data.count, 1u);"));
        assertEquals("its fragment stage writes memory", refusal("data.count = 3u;"));
        assertEquals("its vertex stage writes memory", refusal(VERTEX.replace("void main() {", """
                layout(set = 0, binding = 3, std430) buffer Data { uint count; } data;
                void main() {
                    data.count = 1u;"""), FRAGMENT, BetweenStages.NONE));
        // reading a buffer changes nothing
        depth(VERTEX, FRAGMENT.replace("//effect", "second.x = data.count;"), BetweenStages.NONE);
    }

    @Test
    void refusesWhatDecidesThePixelsDepthItself() {
        assertEquals("it writes its own depth", refusal("gl_FragDepth = 0.5;"));
        assertEquals("its fragment stage writes a sample mask", refusal("gl_SampleMask[0] = 0;"));
        assertEquals("its fragment stage declares gl_FragDepth", refusal(VERTEX, FRAGMENT.replace("void main",
                "layout(depth_greater) out float gl_FragDepth;\nvoid main"), BetweenStages.NONE), "never written");
        assertTrue(refusal(VERTEX, FRAGMENT.replace("void main", "layout(early_fragment_tests) in;\nvoid main"),
                BetweenStages.NONE).startsWith("its fragment stage declares layout"));
    }

    @Test
    void refusesBlendsAndStagesInBetween() {
        for (String blend : new String[] {"SRC_ALPHA ONE_MINUS_SRC_ALPHA ONE ZERO", "ONE ONE ONE ZERO",
                "ONE ZERO ONE ONE"}) {
            assertEquals("it blends", refusal(VERTEX, FRAGMENT, BetweenStages.NONE, PackBlendPlan.Mode.OFF, null,
                    PackBlendPlan.parse(blend)), blend);
        }
        depth(VERTEX, FRAGMENT, BetweenStages.NONE, PackBlendPlan.Mode.OFF, null,
                PackBlendPlan.parse("ONE ZERO ONE ZERO"));
        assertEquals("it has a geometry or tessellation stage",
                refusal(VERTEX, FRAGMENT, new BetweenStages(null, null, "void main() {}")));
    }

    private static String identity(String vertex, String fragment, int... formats) {
        return TerrainDepthStage.identity(vertex, fragment, depth(vertex, fragment, BetweenStages.NONE), formats,
                TerrainDepthStageTest::compile);
    }

    /** What passed its checks once is trusted by this. */
    @Test
    void aProgramIsAnotherWhereItsPipelinesAre() {
        String same = identity(VERTEX, FRAGMENT, 37, 91);
        assertEquals(same, identity(VERTEX + "// a note\n", FRAGMENT, 37, 91));
        assertNotEquals(same, identity(VERTEX.replace("vec4(position, 1.0)", "vec4(position * 1.5, 1.0)"), FRAGMENT,
                37, 91));
        assertNotEquals(same, identity(VERTEX, FRAGMENT.replace("< 0.1", "< 0.2"), 37, 91));
        assertNotEquals(same, identity(VERTEX, FRAGMENT.replace("* 9.0", "* 8.0"), 37, 91), "the colours alone");
        assertNotEquals(same, identity(VERTEX, FRAGMENT, 37, 97), "another attachment");
    }
}
