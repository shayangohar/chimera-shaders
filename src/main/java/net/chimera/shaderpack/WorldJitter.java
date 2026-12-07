// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.Map;

/**
 * Chimera's sub-pixel jitter for DLSS. While DLSS upscales, the last stage before rasterisation of every world
 * program shifts its clip position by {@link UniformRegistry#CLIP_JITTER}, after the pack's own code, so the pack's
 * projection uniforms stay unjittered. Decided once per pack load; off, sources are left as written.
 */
public final class WorldJitter {
    static final String SHIFT = "gl_Position.xy += " + UniformRegistry.CLIP_JITTER + " * gl_Position.w;";
    static final String UNJITTERED_ENTRY = "chimeraUnjitteredMain";
    static final String JITTERED_EMIT = "chimeraJitteredEmitVertex";

    private static volatile boolean enabled;

    private WorldJitter() {}

    /** Whether packs loading from now on take the jitter. */
    public static void setEnabled(boolean on) {
        enabled = on;
    }

    /** Whether the loads from now on, and so the loaded pack, take the jitter. */
    public static boolean enabled() {
        return enabled;
    }

    /** Whether a program in {@code stage} draws the world DLSS upscales: not a post or shadow program. */
    static boolean jitters(UniformRegistry.Stage stage) {
        return stage != UniformRegistry.Stage.POST && !stage.shadowPass();
    }

    /** Whether {@code program} draws the world DLSS upscales, so takes its jitter and mip bias. */
    public static boolean worldProgram(String program) {
        return jitters(FamilyAdapterRegistry.stageFor(program));
    }

    /** A vertex or tessellation evaluation stage that shifts its position once its authored main returns. */
    static String afterEntry(String source) {
        if (!GlslTokenRewriter.containsIdentifier(source, "gl_Position")) return source;
        return declared(GlslTokenRewriter.replaceIdentifiers(source, Map.of("main", UNJITTERED_ENTRY))
                + "\nvoid main() {\n"
                + "    " + UNJITTERED_ENTRY + "();\n"
                + "    " + SHIFT + "\n"
                + "}\n");
    }

    /**
     * A geometry stage whose every EmitVertex shifts the position and keeps the unshifted one for the next
     * vertex. The emit is declared before the first function and defined at the end, as GeometryStageBridge's.
     */
    static String atEmits(String source) {
        if (!GlslTokenRewriter.containsIdentifier(source, "EmitVertex")) return source;
        String renamed = GlslTokenRewriter.replaceIdentifiers(source, Map.of("EmitVertex", JITTERED_EMIT));
        GlslTree tree = GlslTree.parse(renamed);
        for (GlslTree.External external : tree.externals()) {
            if (external instanceof GlslTree.Function) {
                int at = tree.offset(external.range().start());
                return declared(renamed.substring(0, at) + "void " + JITTERED_EMIT + "();\n" + renamed.substring(at)
                        + "\nvoid " + JITTERED_EMIT + "() {\n"
                        + "    vec4 chimeraUnjitteredPosition = gl_Position;\n"
                        + "    " + SHIFT + "\n"
                        + "    EmitVertex();\n"
                        + "    gl_Position = chimeraUnjitteredPosition;\n"
                        + "}\n");
            }
        }
        return source;
    }

    private static String declared(String source) {
        return IrisCoreProfile.insertAfterHeader(source, "uniform vec2 " + UniformRegistry.CLIP_JITTER + ";\n");
    }

    /** How many jitter shifts a converted stage applies; a world program's path to the rasterizer applies one. */
    static int count(String source) {
        if (source == null) return 0;
        int count = 0;
        for (int at = source.indexOf(SHIFT); at >= 0; at = source.indexOf(SHIFT, at + 1)) count++;
        return count;
    }
}
