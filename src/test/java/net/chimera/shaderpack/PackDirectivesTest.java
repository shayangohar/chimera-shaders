// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.shaderpack.options.PendingOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pack-wide directives and GLSL version rules. */
final class PackDirectivesTest {
    /** One version rule for desktop GLSL 110 to 460, compatibility or core, and the declaration rewrites. */
    @Test
    void glslVersionsAndDeclarations() {
        for (String accepted : List.of("#version 110", "#version 120e", "#version 150", "#version 330 core",
                "#version 400 compatibility", "#version 430 compatibility", "#version 460")) {
            assertTrue(GlslVersion.declaredAndSupported(accepted + "\nvoid main() {}"),
                    accepted + " is a desktop version");
        }
        for (String refused : List.of("#version 300 es", "#version 100", "#version 470", "#version 200")) {
            assertTrue(!GlslVersion.declaredAndSupported(refused + "\nvoid main() {}"), refused + " is not");
        }
        assertTrue(GlslVersion.first("#version 400").irisCore() && GlslVersion.first("#version 140 core").irisCore()
                        && !GlslVersion.first("#version 400 compatibility").irisCore()
                        && !GlslVersion.first("#version 130").irisCore(),
                "Iris core mode: the core profile, or 150 and above with no profile");
        assertEquals("writeonly uniform image3D a;\nwriteonly uniform image3D b;",
                GlslTokenRewriter.splitInterfaceDeclarators("writeonly uniform image3D a, b;"),
                "each image of a list takes its own binding");
        assertEquals("layout(rgba8) uniform writeonly image3D a;\nlayout(rgba8) uniform writeonly image3D b;",
                GlslTokenRewriter.splitInterfaceDeclarators("layout(rgba8) uniform writeonly image3D a, b;"),
                "qualifiers on either side of uniform stay on every declarator");
        assertEquals("#define W writeonly\nuniform sampler3D a;\nuniform sampler3D b;",
                GlslTokenRewriter.splitInterfaceDeclarators("#define W writeonly\nuniform sampler3D a, b;"),
                "a directive before the declaration is not a qualifier");
        assertEquals("/* a comment\nover two lines */\n\nin vec3 mc_Entity;",
                GlslMacroExpander.expand(
                        "/* a comment\nover two lines */\n#define attribute in\nattribute vec3 mc_Entity;"),
                "a storage-qualifier alias applies after its definition, lexed as one stream");
    }

    /** Modern GLSL on a Photon-shaped pack, including GL's discard of an output past the route. */
    @Test
    void glslBreadth(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        writeModernEntityProgram(shaders);
        writeCoreProfileBasicProgram(shaders);
        writeVec3ShadowProgram(shaders);
        var analysis = PackProbe.analyze(root);
        for (String name : List.of("gbuffers_entities", "gbuffers_basic", "shadow")) {
            var plan = analysis.plan().program(name);
            assertTrue(plan != null && plan.executable(),
                    name + " must convert: " + (plan == null ? "missing" : plan.deviations()));
        }
        var entities = analysis.plan().program("gbuffers_entities");
        assertTrue(entities.convertedVertex().startsWith("#version 460")
                        && entities.convertedVertex().contains("gl_VertexIndex")
                        && !entities.convertedVertex().contains("attribute"),
                "a 400 compatibility entity vertex converts with its modern declarations: "
                        + entities.convertedVertex());
        assertTrue(entities.deviations().contains("FRAGMENT_OUTPUT_DISCARDED:1")
                        && entities.convertedFragment().contains("vec4 gbuffer_data_1;")
                        && !entities.convertedFragment().contains("unused_pair"),
                "an output past the route is written to nothing, and an unread array function goes: "
                        + entities.deviations() + "\n" + entities.convertedFragment());
        String basic = analysis.plan().program("gbuffers_basic").convertedVertex();
        assertTrue(!basic.contains("vaPosition") && !basic.contains("modelViewMatrix")
                        && basic.contains("ivec2(vec4(vec2(UV2), 0.0, 1.0).xy)"),
                "Iris core names become the host inputs: " + basic);
        assertTrue(analysis.plan().program("shadow").convertedFragment()
                        .contains("layout(location = 0) out vec3 chimeraShadowColor0;"),
                "a shadow colour keeps the type the pack writes");
        var compiled = PackCompileTest.run(root, analysis);
        assertTrue(compiled.failures().isEmpty(), "GLSL breadth compilation: " + compiled.failures());
    }

    /** A half shadow colour keeps its type and replaces the pack's declaration; without 16-bit outputs it widens. */
    @Test
    void aHalfShadowColourKeepsItsType(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        writeVec3ShadowProgram(shaders);
        Files.writeString(shaders.resolve("shadow.fsh"), """
                #version 460 compatibility
                #extension GL_AMD_gpu_shader_half_float : require
                uniform sampler2D gtexture;
                in vec2 uv;
                layout(location = 0) out f16vec3 shadowcolor0;
                /* RENDERTARGETS: 0 */
                void main() {
                    shadowcolor0 = f16vec3(texture(gtexture, uv).rgb);
                }
                """);
        var analysis = PackProbe.analyze(root);
        String fragment = analysis.plan().program("shadow").convertedFragment();
        assertTrue(fragment.contains("layout(location = 0) out f16vec3 chimeraShadowColor0;")
                && !fragment.contains("out f16vec3 shadowcolor0"), fragment);
        var compiled = PackCompileTest.run(root, analysis);
        assertTrue(compiled.failures().isEmpty(), "compilation: " + compiled.failures());
    }

    /** A 400 compatibility entity program: aliased attributes, flat integer and matrix varyings, two outputs. */
    private static void writeModernEntityProgram(Path shaders) throws IOException {
        Files.writeString(shaders.resolve("gbuffers_entities.vsh"), """
                #version 400 compatibility
                #define attribute in
                out vec2 uv;
                flat out uint material_mask;
                flat out mat3 tbn;
                attribute vec4 at_tangent;
                attribute vec3 mc_Entity;
                attribute vec2 mc_midTexCoord;
                void main() {
                    uv = gl_MultiTexCoord0.xy + mc_midTexCoord * 0.0;
                    material_mask = uint(gl_VertexID & 1) + uint(mc_Entity.x);
                    tbn = mat3(at_tangent.xyz, gl_Normal, cross(at_tangent.xyz, gl_Normal));
                    gl_Position = gl_ProjectionMatrix * (gl_ModelViewMatrix * gl_Vertex);
                }
                """);
        Files.writeString(shaders.resolve("gbuffers_entities.fsh"), """
                #version 400 compatibility
                uniform sampler2D gtexture;
                in vec2 uv;
                flat in uint material_mask;
                flat in mat3 tbn;
                layout (location = 0) out vec4 gbuffer_data_0;
                layout (location = 1) out vec4 gbuffer_data_1;
                /* RENDERTARGETS: 1 */
                float[2] unused_pair() { return float[2](0.0, 1.0); }
                void main() {
                    gbuffer_data_0 = texture(gtexture, uv) * float(material_mask + 1u) * tbn[0].x;
                    gbuffer_data_1 = vec4(tbn[2], 1.0);
                }
                """);
    }

    /** A core-profile basic program that reads Iris's core attribute and matrix names. */
    private static void writeCoreProfileBasicProgram(Path shaders) throws IOException {
        Files.writeString(shaders.resolve("gbuffers_basic.vsh"), """
                #version 400
                in vec3 vaPosition;
                in vec4 vaColor;
                in ivec2 vaUV2;
                uniform mat4 modelViewMatrix;
                uniform mat4 projectionMatrix;
                out vec4 tint;
                out vec2 light_levels;
                void main() {
                    tint = vaColor;
                    light_levels = vec2(vaUV2) / 240.0;
                    gl_Position = projectionMatrix * modelViewMatrix * vec4(vaPosition, 1.0);
                }
                """);
        Files.writeString(shaders.resolve("gbuffers_basic.fsh"), """
                #version 400
                in vec4 tint;
                in vec2 light_levels;
                layout (location = 0) out vec4 color;
                /* RENDERTARGETS: 0 */
                void main() {
                    color = tint * light_levels.x;
                }
                """);
    }

    /** A 430 compatibility shadow program that writes a vec3 shadow colour. */
    private static void writeVec3ShadowProgram(Path shaders) throws IOException {
        Files.writeString(shaders.resolve("shadow.vsh"), """
                #version 430 compatibility
                out vec2 uv;
                attribute vec3 mc_Entity;
                void main() {
                    uv = gl_MultiTexCoord0.xy + mc_Entity.xy * 0.0;
                    gl_Position = ftransform();
                }
                """);
        Files.writeString(shaders.resolve("shadow.fsh"), """
                #version 430 compatibility
                uniform sampler2D gtexture;
                in vec2 uv;
                layout (location = 0) out vec3 shadowcolor0_out;
                /* RENDERTARGETS: 0 */
                void main() {
                    shadowcolor0_out = texture(gtexture, uv).rgb;
                }
                """);
    }

    /** Properties.load skips a line's leading whitespace, which Photon's indented switches rely on. */
    @Test
    void indentedProperties(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"),
                "#ifdef MC_GL_RENDERER_INTEL\n\tprogram.composite1.enabled = true\n#else\n"
                        + "\tprogram.composite1.enabled = false\n#endif\n");
        String post = "#version 120\nuniform sampler2D colortex0;\n"
                + "void main() { gl_FragColor = texture2D(colortex0, vec2(0.5)); }\n";
        Files.writeString(shaders.resolve("composite1.fsh"), post);
        Files.writeString(shaders.resolve("final.fsh"), post);
        var analysis = PackProbe.analyze(root);
        assertEquals(Boolean.FALSE, analysis.settings().programEnabled().get("composite1"),
                "an indented program switch applies");
        assertEquals(1, analysis.plan().disabledProgramCount(), "the switched-off program is disabled");
    }

    /**
     * Iris serves the held item uniforms, and their 2 variants, from item.properties and the held stacks
     * (IdMapUniforms); without them a held torch lights nothing.
     */
    @Test
    void heldItems(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectories(root.resolve("shaders"));
        Files.writeString(shaders.resolve("item.properties"), """
                # Item ids
                item.5=torchflower torch \\
                    minecraft:lantern
                item.6=soul_torch leaves:waterlogged=false
                #if MC_VERSION >= 12100
                item.44028=soul_lantern
                #else
                item.9=soul_lantern
                #endif
                item.7=end_rod
                item.7=glowstone
                item.40008=air
                """);
        var parsed = PackItemIdResolver.parse(shaders, PackEngineDefines.standard());
        var items = parsed.resolver();
        assertTrue(parsed.present() && parsed.deviations().isEmpty(), "item.properties parses: " + parsed.deviations());
        assertEquals(5, items.resolve("minecraft:torch"), "a bare name is in minecraft");
        assertEquals(5, items.resolve("minecraft:lantern"), "a continuation line joins its key's list");
        assertEquals(6, items.resolve("soul_torch"), "a lookup without a namespace means minecraft");
        assertEquals(44028, items.resolve("minecraft:soul_lantern"), "#if branches follow the engine macros");
        assertEquals(7, items.resolve("minecraft:glowstone"), "a later line for a key replaces it");
        assertEquals(PackItemIdResolver.UNMAPPED, items.resolve("minecraft:end_rod"),
                "the replaced line's names are gone, as java.util.Properties keeps one value per key");
        assertEquals(40008, items.resolve("minecraft:air"), "an empty hand looks up minecraft:air");
        assertEquals(PackItemIdResolver.UNMAPPED, items.resolve("minecraft:stone"), "an unlisted item is -1");
        assertTrue(items.mappings().keySet().stream().noneMatch(name -> name.contains("=")),
                "state selectors are skipped, as Iris does for items");
        assertTrue(!PackItemIdResolver.parse(root, PackEngineDefines.standard()).present()
                        && PackItemIdResolver.empty().resolve("minecraft:torch") == PackItemIdResolver.UNMAPPED,
                "without item.properties every held item is -1");

        assertTrue(HandLightDirectives.fromProperties(Map.of()).oldHandLight(), "Iris's oldHandLight defaults to on");
        assertTrue(!HandLightDirectives.fromProperties(Map.of("oldHandLight", "false")).oldHandLight(),
                "oldHandLight=false lights each hand separately");
        assertTrue(HandLightDirectives.fromProperties(Map.of("oldHandLight", "nope")).deviations()
                        .contains("OLD_HAND_LIGHT_DIRECTIVE_MALFORMED"), "an unexpected oldHandLight is reported");
    }

    /**
     * Iris skips Minecraft's HUD vignette and underwater overlay while a pack is active unless
     * shaders.properties keeps them (vignette, underwaterOverlay; both default off).
     */
    @Test
    void screenOverlayDirectives() {
        assertEquals(ScreenOverlayDirectives.DEFAULTS, ScreenOverlayDirectives.fromProperties(Map.of()),
                "Iris's vignette and underwaterOverlay default to off");
        for (String key : List.of("vignette", "underwaterOverlay")) {
            for (String value : List.of("true", "1", " true ")) {
                var directives = ScreenOverlayDirectives.fromProperties(Map.of(key, value));
                assertTrue(screenOverlay(directives, key) && directives.deviations().isEmpty(),
                        key + "=" + value + " keeps the overlay");
            }
            for (String value : List.of("false", "0")) {
                var directives = ScreenOverlayDirectives.fromProperties(Map.of(key, value));
                assertTrue(!screenOverlay(directives, key) && directives.deviations().isEmpty(),
                        key + "=" + value + " skips the overlay");
            }
            var malformed = ScreenOverlayDirectives.fromProperties(Map.of(key, "yes"));
            assertTrue(!screenOverlay(malformed, key)
                            && malformed.deviations().contains("SCREEN_OVERLAY_DIRECTIVE_MALFORMED:" + key),
                    "an unexpected " + key + " keeps Iris's default and is reported: " + malformed);
        }
    }

    /** Iris's frustum.culling defaults to on; a shaders.properties #ifdef can turn it off, so options decide it. */
    @Test
    void frustumCullingFollowsTheDirective(@TempDir Path root) throws IOException {
        assertEquals(CullingDirectives.DEFAULTS, CullingDirectives.fromProperties(Map.of()), "on unless a pack says");
        assertTrue(!CullingDirectives.fromProperties(Map.of("frustum.culling", "false")).frustumCulling());
        CullingDirectives malformed = CullingDirectives.fromProperties(Map.of("frustum.culling", "off"));
        assertTrue(malformed.frustumCulling()
                        && malformed.deviations().contains("CULLING_DIRECTIVE_MALFORMED:frustum.culling"),
                "an unexpected value keeps Iris's default and is reported: " + malformed);
        for (String define : List.of("//#define WORLD_CURVATURE", "#define WORLD_CURVATURE")) {
            Path shaders = Files.createDirectories(root.resolve(define.startsWith("//") ? "off" : "on")
                    .resolve("shaders"));
            Files.writeString(shaders.resolve("shaders.properties"),
                    "#ifdef WORLD_CURVATURE\nfrustum.culling=false\n#endif\n");
            Files.writeString(shaders.resolve("final.fsh"), "#version 120\n" + define + """

                    uniform sampler2D colortex0;
                    void main() {
                    #ifdef WORLD_CURVATURE
                        gl_FragColor = vec4(1.0);
                    #else
                        gl_FragColor = texture2D(colortex0, vec2(0.5));
                    #endif
                    }
                    """);
            PackPlan plan = PackProbe.analyze(shaders.getParent()).plan();
            assertEquals(define.startsWith("//"), plan.cullingDirectives().frustumCulling(), define);
        }
        // BSL's case: World Curvature is off in the source, and the player turns it on
        Path off = root.resolve("off");
        try (PackSource.LoadResult loaded = PackSource.loadResult(off, "minecraft:overworld",
                new PendingOptions.Drained(Map.of("WORLD_CURVATURE", "true"), false))) {
            assertTrue(!PackProbe.analyze(off, loaded).plan().cullingDirectives().frustumCulling(),
                    "the player's option reaches shaders.properties");
        }
    }

    @Test
    void screenOverlays(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), "vignette=true\nunderwaterOverlay=1\n");
        Files.writeString(shaders.resolve("final.fsh"), """
                #version 120
                uniform sampler2D colortex0;
                void main() {
                    gl_FragColor = texture2D(colortex0, vec2(0.5));
                }
                """);
        var overlays = PackProbe.analyze(root).plan().screenOverlays();
        assertTrue(overlays.vignette() && overlays.underwaterOverlay(),
                "the pack plan reads shaders.properties vignette and underwaterOverlay: " + overlays);
    }

    @Test
    void screenOverlayHooks() throws IOException {
        MixinBytecode.assertCancellingHeadInject("net/chimera/mixin/ChimeraGuiVignetteMixin",
                "net/minecraft/client/gui/Gui", "renderVignette", false);
        MixinBytecode.assertCancellingHeadInject("net/chimera/mixin/ChimeraScreenEffectWaterMixin",
                "net/minecraft/client/renderer/ScreenEffectRenderer", "renderWater", true);
        MixinBytecode.assertMixinRegistered("ChimeraGuiVignetteMixin");
        MixinBytecode.assertMixinRegistered("ChimeraScreenEffectWaterMixin");
        assertTrue(sessionScoped("screenOverlays", "screenOverlays"),
                "the main pass reads the overlay switches per pack session and drops them with it");
    }

    /** Whether loading a pack reads {@code planMethod} from its plan and unloading clears the pass's {@code field}. */
    private static boolean sessionScoped(String planMethod, String field) throws IOException {
        var pass = MixinBytecode.nativeClass("net/chimera/render/PackSessionLifecycle");
        boolean loads = false;
        boolean clears = false;
        for (var instruction : MixinBytecode.instructionsThrough(pass, "loadPackConfig")) {
            loads |= instruction instanceof MethodInsnNode call
                    && call.owner.equals("net/chimera/shaderpack/PackPlan") && call.name.equals(planMethod);
        }
        for (var instruction : MixinBytecode.instructionsThrough(pass, "cleanUpPackVariant")) {
            clears |= instruction instanceof FieldInsnNode put
                    && put.getOpcode() == Opcodes.PUTFIELD && put.name.equals(field);
        }
        return loads && clears;
    }

    /**
     * Iris's particle ordering: particles.ordering names it, separateEntityDraws (either value) sets
     * mixed, particles.before.deferred sets before while nothing else has, and unset means after.
     * The keys apply in the order they first appear, each with its last value.
     */
    @Test
    void particleOrdering() {
        assertEquals(ParticleDirectives.DEFAULTS, particles(), "no keys: every particle draws after deferred");
        assertEquals(ParticleDirectives.Ordering.MIXED, particles("particles.ordering", "mixed").ordering());
        assertEquals(ParticleDirectives.Ordering.BEFORE, particles("particles.ordering", " Before ").ordering(),
                "Iris trims and upper-cases the name");
        assertEquals(ParticleDirectives.Ordering.BEFORE, particles("particles.before.deferred", "true").ordering());
        assertEquals(ParticleDirectives.Ordering.AFTER,
                particles("particles.ordering", "after", "particles.before.deferred", "true").ordering(),
                "particles.before.deferred only applies while the ordering is unset");
        assertEquals(new ParticleDirectives(ParticleDirectives.Ordering.MIXED, false, List.of()),
                particles("separateEntityDraws", "false"), "separateEntityDraws=false still sets mixed");
        assertEquals(ParticleDirectives.Ordering.MIXED,
                particles("particles.ordering", "after", "separateEntityDraws", "true").ordering(),
                "superDuperVanilla: the separateEntityDraws below particles.ordering=after wins");
        assertEquals(ParticleDirectives.Ordering.AFTER,
                particles("separateEntityDraws", "true", "particles.ordering", "after").ordering());
        Map<String, String> repeated = new LinkedHashMap<>();
        repeated.put("particles.ordering", "after");
        repeated.put("separateEntityDraws", "true");
        repeated.put("particles.ordering", "before");
        assertEquals(ParticleDirectives.Ordering.MIXED, ParticleDirectives.fromOrderedProperties(repeated).ordering(),
                "a repeated key keeps its first position");
        var unknown = particles("particles.ordering", "sideways", "separateEntityDraws", "yes");
        assertTrue(unknown.ordering() == ParticleDirectives.Ordering.AFTER && unknown.deviations().containsAll(List.of(
                        "PARTICLE_ORDERING_UNKNOWN:sideways", "PARTICLE_DIRECTIVE_MALFORMED:separateEntityDraws")),
                "unknown values are reported and leave the ordering unset: " + unknown);

        var before = ParticleDirectives.Ordering.BEFORE;
        var mixed = ParticleDirectives.Ordering.MIXED;
        var after = ParticleDirectives.Ordering.AFTER;
        assertTrue(before.early(true) && before.early(false) && before.drawsIn(true) && !before.drawsIn(false),
                "before draws every particle in NeoForge's early call and skips the late one");
        assertTrue(mixed.early(false) && !mixed.early(true) && mixed.drawsIn(true) && mixed.drawsIn(false),
                "mixed keeps NeoForge's split: opaque early, translucent late");
        assertTrue(!after.early(true) && !after.early(false) && !after.drawsIn(true) && after.drawsIn(false),
                "after draws every particle in the late call");
    }

    /** The parse keeps file order, which sorting would lose: here it puts separateEntityDraws first. */
    @Test
    void particleOrderingFollowsTheFile(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), """
                separateEntityDraws = true
                #ifdef NEVER_DEFINED
                particles.ordering = before
                #else
                particles.ordering = after
                #endif
                """);
        Files.writeString(shaders.resolve("final.fsh"), """
                #version 120
                uniform sampler2D colortex0;
                void main() {
                    gl_FragColor = texture2D(colortex0, vec2(0.5));
                }
                """);
        var particles = PackProbe.analyze(root).plan().particleDirectives();
        assertEquals(new ParticleDirectives(ParticleDirectives.Ordering.AFTER, true, List.of()), particles);
    }

    /** Iris's sky switches, all on by default; {@code sun=off} is no boolean to Iris, so the sun stays. */
    @Test
    void skyDirectives() {
        assertEquals(SkyDirectives.DEFAULTS, SkyDirectives.fromProperties(Map.of()), "every part of the sky draws");
        var bliss = SkyDirectives.fromProperties(Map.of("stars", "false", "sun", "0", "moon", "true"));
        assertTrue(!bliss.stars() && !bliss.sun() && bliss.moon() && bliss.sky() && bliss.deviations().isEmpty(),
                "stars=false and sun=0 drop those parts: " + bliss);
        var mellow = SkyDirectives.fromProperties(Map.of("sun", "off", "sky", "false"));
        assertTrue(mellow.sun() && !mellow.sky() && mellow.deviations().equals(List.of("SKY_DIRECTIVE_MALFORMED:sun")),
                "an unexpected value keeps Iris's default and is reported: " + mellow);
    }

    /** Pegasus 0.5 and RenderPearl 2.4.0 turn rain.depth on; Zephyr Starlight turns the game's splashes off. */
    @Test
    void weatherDirectives() {
        assertEquals(WeatherDirectives.DEFAULTS, WeatherDirectives.fromProperties(Map.of()), "rain writes no depth");
        var zephyr = WeatherDirectives.fromProperties(Map.of("weather", "true false"));
        assertTrue(zephyr.falls() && !zephyr.splashes(), zephyr.toString());
        var off = WeatherDirectives.fromProperties(Map.of("weather", "false"));
        assertTrue(!off.falls() && off.splashes(), "one switch leaves the splashes alone, as in Iris: " + off);
        assertTrue(WeatherDirectives.fromProperties(Map.of("rain.depth", "true")).rainDepth());
        var malformed = WeatherDirectives.fromProperties(Map.of("rain.depth", "yes"));
        assertTrue(!malformed.rainDepth()
                        && malformed.deviations().equals(List.of("WEATHER_DIRECTIVE_MALFORMED:rain.depth")),
                "an unexpected value keeps Iris's default and is reported: " + malformed);
    }

    /** Iris expands option names in the value, so an option can switch the rain. */
    @Test
    void anOptionMaySwitchTheWeather(@TempDir Path root) throws IOException {
        Path shaders = Files.createDirectory(root.resolve("shaders"));
        Files.writeString(shaders.resolve("shaders.properties"), "weather = RAIN SPLASHES\n");
        Files.writeString(shaders.resolve("composite.fsh"), """
                #version 120
                #define RAIN true // [true false]
                #define SPLASHES false // [true false]
                void main() { gl_FragData[0] = vec4(RAIN && SPLASHES); }
                """);
        WeatherDirectives weather = PackProbe.analyze(root).plan().weatherDirectives();
        assertTrue(weather.falls() && !weather.splashes(), weather.toString());
    }

    private static ParticleDirectives particles(String... keyValues) {
        Map<String, String> properties = new LinkedHashMap<>();
        for (int index = 0; index + 1 < keyValues.length; index += 2) {
            properties.put(keyValues[index], keyValues[index + 1]);
        }
        return ParticleDirectives.fromOrderedProperties(properties);
    }

    static boolean screenOverlay(ScreenOverlayDirectives directives, String key) {
        return key.equals("vignette") ? directives.vignette() : directives.underwaterOverlay();
    }
}
