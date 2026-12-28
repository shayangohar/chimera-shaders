// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which packs' shadow terrain can go without what the map would never show. */
final class ShadowTerrainCutsTest {
    private static final String VSH = "#version 120\nvoid main() { gl_Position = ftransform(); }\n";
    private static final String FSH = "#version 120\nvoid main() { gl_FragData[0] = vec4(1.0); }\n";
    private static final String STORING_VSH = """
            #version 430 compatibility
            layout(rgba8) uniform image3D voxels;
            void main() { imageStore(voxels, ivec3(0), vec4(1.0)); gl_Position = ftransform(); }
            """;
    private static final String VOXELS = "image.voxels=voxelSampler RGBA RGBA8 UNSIGNED_BYTE true false 32 32 32\n";
    private static final String SPLITTING_GSH = """
            #version 330 compatibility
            layout(triangles) in;
            layout(triangle_strip, max_vertices = 3) out;
            void main() {
                for (int i = 0; i < 3; i++) { gl_Position = gl_in[i].gl_Position; EmitVertex(); }
                EndPrimitive();
            }
            """;

    @Test
    void aShadowProgramThatOnlyDrawsAllowsBoth(@TempDir Path root) throws Exception {
        ShadowTerrainCuts cuts = cuts(root, "", Map.of("shadow.vsh", VSH, "shadow.fsh", FSH));
        assertTrue(cuts.faces() && cuts.sections(), cuts.toString());
    }

    @Test
    void storedImagesAGeometryStageAndTheOldVoxelZoneKeepEveryQuad(@TempDir Path root) throws Exception {
        assertEquals("shadow_cutout stores to images", cuts(root.resolve("a"), VOXELS,
                Map.of("shadow.vsh", STORING_VSH, "shadow.fsh", FSH)).facesOff());
        assertEquals("shadow.culling is DISTANCE", cuts(root.resolve("b"), "",
                Map.of("shadow.vsh", VSH, "shadow.gsh", SPLITTING_GSH, "shadow.fsh", FSH)).facesOff());
        assertEquals("shadow_cutout has a geometry stage", cuts(root.resolve("c"), "shadow.culling=true\n",
                Map.of("shadow.vsh", VSH, "shadow.gsh", SPLITTING_GSH, "shadow.fsh", FSH)).facesOff());
        assertEquals("shadow.culling is SAFE_ZONE", cuts(root.resolve("d"), "shadow.culling=reversed\n",
                Map.of("shadow.vsh", VSH, "shadow.fsh", FSH)).facesOff());
    }

    @Test
    void aBoundStorageBufferKeepsEveryQuad(@TempDir Path root) throws Exception {
        String counting = """
                #version 430 compatibility
                layout(std430, binding = 0) buffer Counts { int seen; };
                void main() { atomicAdd(seen, 1); gl_Position = ftransform(); }
                """;
        assertEquals("shadow_cutout binds storage buffers", cuts(root, "bufferObject.0=16\n",
                Map.of("shadow.vsh", counting, "shadow.fsh", FSH)).facesOff());
    }

    /** As BSL's family has it, with the function there only when on, though one pack always declares the constant. */
    @Test
    void aPackThatBendsTheWorldKeepsEveryQuadWhileItDoes(@TempDir Path root) throws Exception {
        String vertex = """
                #version 120
                %s#define WORLD_CURVATURE
                const float curvatureInverse = 1.0 / 256.0;
                #ifdef WORLD_CURVATURE
                float WorldCurvature(vec2 pos) { return dot(pos, pos) / 256.0; }
                #endif
                void main() {
                    vec4 position = gl_Vertex;
                #ifdef WORLD_CURVATURE
                    position.y -= WorldCurvature(position.xz); // the curvature of the world
                #endif
                    gl_Position = gl_ModelViewProjectionMatrix * position;
                }
                """;
        ShadowTerrainCuts flat = cuts(root.resolve("a"), "",
                Map.of("shadow.vsh", vertex.formatted("//"), "shadow.fsh", FSH));
        assertTrue(flat.faces() && flat.sections(), flat.toString());
        ShadowTerrainCuts curved = cuts(root.resolve("b"), "",
                Map.of("shadow.vsh", vertex.formatted(""), "shadow.fsh", FSH));
        assertEquals("shadow_cutout bends the world", curved.facesOff());
        assertEquals("shadow_cutout bends the world", curved.sectionsOff());
        ShadowTerrainCuts mirror = cuts(root.resolve("c"), "", Map.of("shadow.vsh", """
                #version 120
                void doMirrorDimension(inout vec4 position) { position.y += 15.0 * sin(position.x); }
                void main() {
                    vec4 position = gl_Vertex;
                    doMirrorDimension(position);
                    gl_Position = gl_ModelViewProjectionMatrix * position;
                }
                """, "shadow.fsh", FSH));
        assertEquals("shadow_cutout bends the world", mirror.facesOff());
    }

    /** Iris draws solid and cutout terrain with shadow_cutout, which falls back to shadow; water has its own. */
    @Test
    void eachLayersOwnProgramDecides(@TempDir Path root) throws Exception {
        ShadowTerrainCuts water = cuts(root.resolve("a"), VOXELS, Map.of("shadow.vsh", VSH, "shadow.fsh", FSH,
                "shadow_water.vsh", STORING_VSH, "shadow_water.fsh", FSH));
        assertTrue(water.faces(), water.toString());
        assertEquals("shadow_water stores to images", water.sectionsOff());
        ShadowTerrainCuts cutout = cuts(root.resolve("b"), VOXELS, Map.of("shadow.vsh", VSH, "shadow.fsh", FSH,
                "shadow_cutout.vsh", STORING_VSH, "shadow_cutout.fsh", FSH));
        assertEquals("shadow_cutout stores to images", cutout.facesOff());
    }

    @Test
    void aPassOverTheWholeMapKeepsEverySection(@TempDir Path root) throws Exception {
        ShadowTerrainCuts cuts = cuts(root, "", Map.of("shadow.vsh", VSH, "shadow.fsh", FSH, "shadowcomp.vsh", VSH,
                "shadowcomp.fsh", "#version 120\nvoid main() { gl_FragData[0] = vec4(0.5); }\n"));
        assertTrue(cuts.faces(), cuts.toString());
        assertEquals("shadowcomp reads the whole map", cuts.sectionsOff());
        ShadowTerrainCuts compute = cuts(root.resolve("compute"), "", Map.of("shadow.vsh", VSH, "shadow.fsh", FSH,
                "shadowcomp.csh", """
                #version 430 compatibility
                layout(local_size_x = 8, local_size_y = 8) in;
                const ivec3 workGroups = ivec3(1, 1, 1);
                layout(rgba8) uniform image2D shadowcolorimg0;
                void main() { imageStore(shadowcolorimg0, ivec2(gl_GlobalInvocationID.xy), vec4(1.0)); }
                """));
        assertEquals("shadowcomp reads the whole map", compute.sectionsOff());
    }

    @Test
    void entitiesGoByTheirOwnProgramAndTheGroundsAbove(@TempDir Path root) throws Exception {
        Map<String, String> plain = Map.of("shadow.vsh", VSH, "shadow.fsh", FSH);
        assertTrue(cuts(root.resolve("a"), "", plain).casters());
        Map<String, String> storing = new HashMap<>(plain);
        storing.putAll(Map.of("shadow_entities.vsh", STORING_VSH, "shadow_entities.fsh", FSH));
        ShadowTerrainCuts own = cuts(root.resolve("b"), VOXELS, storing);
        assertTrue(own.sections(), own.toString());
        assertEquals("shadow_entities stores to images", own.castersOff());
        assertEquals("shadow_cutout stores to images", cuts(root.resolve("c"), VOXELS,
                Map.of("shadow.vsh", STORING_VSH, "shadow.fsh", FSH)).castersOff());
        Map<String, String> whole = new HashMap<>(plain);
        whole.putAll(Map.of("shadowcomp.vsh", VSH, "shadowcomp.fsh", FSH));
        assertTrue(cuts(root.resolve("d"), "", whole).casters(), "the whole map is the same");
    }

    /** What Distant Horizons' LODs cast with their own program, whatever the terrain's does. */
    @Test
    void lodsGoByTheirOwnProgram(@TempDir Path root) throws Exception {
        Map<String, String> files = new HashMap<>(Map.of("shadow.vsh", STORING_VSH, "shadow.fsh", FSH, "dh_terrain.vsh",
                LodProgramsTest.VERTEX, "dh_terrain.fsh", LodProgramsTest.FRAGMENT, "dh_shadow.vsh", VSH,
                "dh_shadow.fsh", FSH));
        assertEquals("they cast none", cuts(root.resolve("a"), VOXELS, files).lodsOff());
        PackEngineDefines.setDistantHorizons(true);
        try {
            ShadowTerrainCuts drawn = cuts(root.resolve("b"), VOXELS, files);
            assertTrue(drawn.lods() && !drawn.faces(), drawn.toString());
            assertEquals("shadow.culling is SAFE_ZONE", cuts(root.resolve("c"), VOXELS + "shadow.culling=reversed\n",
                    files).lodsOff());
            files.put("dh_shadow.vsh", STORING_VSH);
            assertEquals("dh_shadow stores to images", cuts(root.resolve("d"), VOXELS, files).lodsOff());
        } finally {
            PackEngineDefines.setDistantHorizons(false);
        }
    }

    private static ShadowTerrainCuts cuts(Path root, String properties, Map<String, String> files) throws Exception {
        Path shaders = Files.createDirectories(root.resolve("pack/shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), properties);
        for (var file : files.entrySet()) Files.writeString(shaders.resolve(file.getKey()), file.getValue());
        PackProbe.Analysis analysis = PackProbe.analyze(root.resolve("pack"));
        return ShadowTerrainCuts.of(analysis.plan(), analysis.passComputes());
    }
}
