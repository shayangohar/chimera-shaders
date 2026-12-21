// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.flywheel;

import dev.engine_room.flywheel.api.layout.Layout;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import net.chimera.shaderpack.InstancedTerrainStage;
import net.chimera.shaderpack.ObjectMotionOutput;
import net.minecraft.resources.ResourceLocation;

/**
 * Composes a program's two stages as Vulkan GLSL. The instance, material, fog, cutout and light shaders are the
 * mods' own, written for Flywheel's OpenGL backends; around them go Chimera's versions of the internals those
 * backends supply, which read storage buffers and one uniform block instead of buffer textures and loose uniforms.
 */
final class ShaderAssembly {
    /** A descriptor binding the internals declare; a pipeline's layout has them in this order. */
    enum Binding {
        UNIFORMS, DRAW, INSTANCES, EMBEDDINGS, LIGHT_LUT, LIGHT_SECTIONS, DIFFUSE_TEXTURE, OVERLAY_TEXTURE,
        LIGHT_TEXTURE,
        /** Declared by breaking-overlay programs only. */
        CRUMBLING_TEXTURE
    }

    private static final ResourceLocation API_VERTEX = internal("api.vert");
    private static final ResourceLocation API_FRAGMENT = internal("api.frag");
    private static final ResourceLocation MAIN_VERTEX = internal("main.vert");
    private static final ResourceLocation MAIN_FRAGMENT = internal("main.frag");
    private static final ResourceLocation PACK_API_VERTEX = internal("pack_api.vert");
    private static final ResourceLocation PACK_MAIN_VERTEX = internal("pack_main.vert");
    private static final ResourceLocation PACK_TERRAIN_MAIN_VERTEX = internal("pack_terrain_main.vert");
    private static final ResourceLocation PACK_API_FRAGMENT = internal("pack_api.frag");
    private static final ResourceLocation PACK_MAIN_FRAGMENT = internal("pack_main.frag");
    /**
     * Flywheel's values on their way to a Colorwheel program's fragment stage: what pack_terrain_main.vert writes and
     * what pack_api.frag reads, each at a location given as a number for ObjectMotionOutput to see.
     */
    private static final List<Varying> COLORWHEEL_VARYINGS = List.of(
            new Varying(false, "vec4", "_chimera_vertexPos", "flw_vertexPos"),
            new Varying(false, "vec4", "_chimera_vertexColor", "flw_vertexColor"),
            new Varying(false, "vec2", "_chimera_vertexTexCoord", "flw_vertexTexCoord"),
            new Varying(true, "ivec2", "_chimera_vertexOverlay", "flw_vertexOverlay"),
            new Varying(false, "vec2", "_chimera_vertexLight", "flw_vertexLight"),
            new Varying(false, "vec3", "_chimera_vertexNormal", "flw_vertexNormal"),
            new Varying(false, "vec4", "_chimera_vertexTangent", "clrwl_vertexTangent"));
    private static final ResourceLocation INSTANCED_VERTEX = internal("instanced_vertex.glsl");
    private static final ResourceLocation CULL_API = internal("cull_api.glsl");
    private static final ResourceLocation CULL_MAIN = internal("cull_main.glsl");
    /** The inputs of Chimera's entity vertex layout, which pack_api.vert declares again as globals. */
    private static final List<String> ENTITY_INPUTS = List.of("Position", "Color", "UV0", "UV1", "UV2", "Normal",
            "EntityIds", "MidTexCoord", "ChimeraPackedTangent");
    /** One of them as a converted vertex stage declares it. */
    private static final Pattern ENTITY_INPUT = Pattern.compile("layout\\(location = \\d+\\) in \\w+ (?:"
            + String.join("|", ENTITY_INPUTS) + ");");
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(");
    /** Flywheel's cutout that discards nothing; with it a program has no discard at all. */
    private static final ResourceLocation NO_CUTOUT = ResourceLocation.fromNamespaceAndPath("flywheel",
            "cutout/off.glsl");

    private final ShaderSources sources;
    private final FlywheelSettings settings;

    ShaderAssembly(ShaderSources sources) {
        this(sources, FlywheelSettings.DEFAULT);
    }

    ShaderAssembly(ShaderSources sources, FlywheelSettings settings) {
        this.sources = sources;
        this.settings = settings;
    }

    private static ResourceLocation internal(String file) {
        return ResourceLocation.fromNamespaceAndPath("chimera", "internal/" + file);
    }

    /** @throws IllegalStateException when a shader file is missing or includes itself */
    String vertex(ProgramKey key) {
        StringBuilder glsl = header(key);
        appendVertex(key, API_VERTEX, List.of(MAIN_VERTEX), glsl);
        return glsl.toString();
    }

    /**
     * A shader pack's block-entity vertex stage made to draw instances. Flywheel's vertex stage runs first and its
     * results stand where the pack's stage read vertex attributes, so the pack's own code, and its fragment stage,
     * run unchanged. Flywheel's code comes first in the file, out of reach of the pack's macros.
     *
     * @param packVertex   the pack program's vertex stage on Chimera's entity vertex layout, descriptors bound
     * @param firstBinding the first descriptor binding the pack program leaves free; the six buffers follow it
     * @throws IllegalStateException when the stage is not on the entity layout, or a shader file is missing
     */
    String packVertex(ProgramKey key, String packVertex, int firstBinding) {
        int found = (int) ENTITY_INPUT.matcher(packVertex).results().count();
        boolean main = MAIN.matcher(packVertex).find();
        if (!packVertex.startsWith("#version") || found != ENTITY_INPUTS.size() || !main) {
            throw new IllegalStateException("not an entity-layout vertex stage: " + found + " of "
                    + ENTITY_INPUTS.size() + " inputs" + (main ? "" : ", no main"));
        }
        return inFront(ENTITY_INPUT.matcher(packVertex).replaceAll(""),
                vertexFront(key, firstBinding, "", PACK_MAIN_VERTEX));
    }

    /**
     * A shader pack's terrain, water or shadow vertex stage made to draw instances of block geometry: Flywheel's
     * stage fills what the pack's stage read from a terrain vertex.
     *
     * @throws IllegalStateException when the stage is not a converted terrain stage, or a shader file is missing
     */
    String packTerrainVertex(ProgramKey key, String packVertex, int firstBinding) {
        return packTerrainVertex(key, packVertex, firstBinding, "");
    }

    private String packTerrainVertex(ProgramKey key, String packVertex, int firstBinding, String defined) {
        if (!MAIN.matcher(packVertex).find()) throw new IllegalStateException("a terrain vertex stage with no main");
        return inFront(InstancedTerrainStage.fedByGlobals(packVertex),
                vertexFront(key, firstBinding, defined, PACK_TERRAIN_MAIN_VERTEX));
    }

    /**
     * A Colorwheel program's stages made to draw instances of block geometry. The vertex stage is
     * {@link #packTerrainVertex}'s, which passes Flywheel's values on after the pack's varyings. In front of the
     * fragment stage go the material's fragment, light and cutout shaders and the clrwl_computeFragment that runs
     * them, so a part lights and discards per pixel, as Flywheel's own fragment stage does. With the pack's
     * {@code oldLighting} the light also shades each face, as Colorwheel's CLRWL_OLD_LIGHTING does.
     *
     * @throws IllegalStateException    when the vertex stage is not a converted terrain stage, or a shader file is
     *                                  missing
     * @throws IllegalArgumentException when the stages leave too few varying locations
     */
    ObjectMotionOutput.Stages packColorwheel(ProgramKey key, String packVertex, String packFragment,
                                             int firstBinding, boolean oldLighting) {
        int first = ObjectMotionOutput.freeVaryings(packVertex, packFragment, COLORWHEEL_VARYINGS.size());
        String defined = "#define _CHIMERA_COLORWHEEL\n";
        String vertex = packTerrainVertex(key, packVertex, firstBinding, defined + varyings("out", first));
        StringBuilder front = new StringBuilder(defined).append(varyings("in", first));
        if (!key.cutout().equals(NO_CUTOUT)) front.append("#define _FLW_USE_DISCARD\n");
        if (oldLighting) front.append("#define _CHIMERA_OLD_LIGHTING\n");
        front.append(defines(key, firstBinding));
        Set<ResourceLocation> done = new HashSet<>();
        for (ResourceLocation each : List.of(PACK_API_FRAGMENT, key.materialFragment(), key.light(), key.cutout(),
                PACK_MAIN_FRAGMENT)) {
            sources.append(each, done, front);
        }
        return new ObjectMotionOutput.Stages(vertex, inFront(packFragment, front));
    }

    /** A value a Colorwheel program's vertex stage passes, written as {@code vertex} and read as {@code fragment}. */
    private record Varying(boolean flat, String type, String vertex, String fragment) {
    }

    /** Flywheel's values as the vertex stage writes them ({@code out}) or the fragment stage reads them. */
    private static String varyings(String direction, int first) {
        StringBuilder glsl = new StringBuilder();
        for (int i = 0; i < COLORWHEEL_VARYINGS.size(); i++) {
            Varying varying = COLORWHEEL_VARYINGS.get(i);
            glsl.append("layout(location = ").append(first + i).append(") ").append(varying.flat() ? "flat " : "")
                    .append(direction).append(' ').append(varying.type()).append(' ')
                    .append(direction.equals("out") ? varying.vertex() : varying.fragment()).append(";\n");
        }
        return glsl.toString();
    }

    /** Flywheel's vertex stage, which ends in {@code main} calling the pack's, after the {@code defined} macros. */
    private String vertexFront(ProgramKey key, int firstBinding, String defined, ResourceLocation main) {
        StringBuilder glsl = new StringBuilder(defined).append(defines(key, firstBinding));
        // the material's light shader follows the lookups it calls
        appendVertex(key, PACK_API_VERTEX, List.of(INSTANCED_VERTEX, key.light(), main), glsl);
        return glsl.toString();
    }

    /** {@code pack} with {@code front} after its version line, every main renamed for Flywheel's to call. */
    private static String inFront(String pack, CharSequence front) {
        // every main, as a pack may keep one for each way its options can be set
        String renamed = MAIN.matcher(pack).replaceAll("void chimeraPackMain(");
        int versionEnd = renamed.indexOf('\n') + 1;
        return renamed.substring(0, versionEnd) + front + renamed.substring(versionEnd);
    }

    private void appendVertex(ProgramKey key, ResourceLocation api, List<ResourceLocation> tail,
                              StringBuilder glsl) {
        Set<ResourceLocation> done = new HashSet<>();
        sources.append(api, done, glsl);
        glsl.append(InstanceGlsl.struct(key.instance().layout())).append('\n');
        sources.append(key.instance().vertexShader(), done, glsl);
        sources.append(key.materialVertex(), done, glsl);
        glsl.append(InstanceGlsl.unpack(key.instance().layout())).append('\n');
        for (ResourceLocation each : tail) sources.append(each, done, glsl);
    }

    /**
     * The compute stage that culls instances of {@code layout} around their type's bounding sphere shader, as
     * Flywheel's indirect backend builds its cull pass.
     *
     * @throws IllegalStateException when a shader file is missing or includes itself
     */
    String cull(Layout layout, ResourceLocation boundingSphere) {
        StringBuilder glsl = new StringBuilder("#version 460\n");
        Set<ResourceLocation> done = new HashSet<>();
        sources.append(CULL_API, done, glsl);
        glsl.append(InstanceGlsl.struct(layout)).append('\n');
        glsl.append(InstanceGlsl.unpack(layout)).append('\n');
        sources.append(boundingSphere, done, glsl);
        sources.append(CULL_MAIN, done, glsl);
        return glsl.toString();
    }

    /** @throws IllegalStateException when a shader file is missing or includes itself */
    String fragment(ProgramKey key) {
        StringBuilder glsl = header(key);
        if (!key.cutout().equals(NO_CUTOUT)) glsl.append("#define _FLW_USE_DISCARD\n");
        Set<ResourceLocation> done = new HashSet<>();
        sources.append(API_FRAGMENT, done, glsl);
        sources.append(key.materialFragment(), done, glsl);
        sources.append(key.fog(), done, glsl);
        sources.append(key.light(), done, glsl);
        sources.append(key.cutout(), done, glsl);
        sources.append(MAIN_FRAGMENT, done, glsl);
        return glsl.toString();
    }

    /** Flywheel's own stages; only these show a debug view, as a pack's fragment stage is the pack's. */
    private StringBuilder header(ProgramKey key) {
        StringBuilder glsl = new StringBuilder("#version 460\n");
        if (settings.debugMode() != 0) {
            glsl.append("#define _CHIMERA_DEBUG_MODE ").append(settings.debugMode()).append('\n');
        }
        return glsl.append(defines(key, 0));
    }

    /** What follows the version line; a binding is its ordinal counted from {@code firstBinding}. */
    private StringBuilder defines(ProgramKey key, int firstBinding) {
        StringBuilder glsl = new StringBuilder();
        if (key.context() == ProgramKey.Context.EMBEDDED) glsl.append("#define FLW_EMBEDDED\n");
        if (key.context() == ProgramKey.Context.CRUMBLING) glsl.append("#define _FLW_CRUMBLING\n");
        // how flw_light smooths the light it looks up, as Flywheel's setting has it
        glsl.append("#define _FLW_LIGHT_SMOOTHNESS ").append(settings.lightSmoothness()).append('\n');
        if (settings.innerFaceCorrection()) glsl.append("#define _FLW_INNER_FACE_CORRECTION\n");
        for (Binding binding : Binding.values()) {
            glsl.append("#define _CHIMERA_").append(binding).append(' ').append(firstBinding + binding.ordinal())
                    .append('\n');
        }
        return glsl.append('\n').append(FlwUniform.glsl(firstBinding + Binding.UNIFORMS.ordinal())).append('\n');
    }
}
