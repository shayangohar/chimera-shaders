// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Vertex inputs with no vertex data behind them. GL then reads the current generic attribute,
 * (0, 0, 0, 1) unless set, cut to the declared type. Each such input becomes a constant of that
 * value, so the stage keeps its GLSL scoping and no bridge has to serve or refuse it.
 *
 * at_tangent reads a unit tangent instead. Packs normalise it, which would make a constant NaN of GL's default, and
 * NVIDIA's Vulkan compiler then leaves the stage's other outputs unwritten.
 */
final class UnboundAttributes {
    private UnboundAttributes() {}

    /** The attribute names Iris binds vertex data to (Iris: ProgramCreator, IrisVertexFormats). */
    static final Set<String> IRIS_BOUND = Set.of(
            "Position", "Color", "UV0", "UV1", "UV2", "Normal",
            "iris_Entity", "mc_Entity", "mc_midTexCoord", "at_tangent", "at_midBlock",
            "vaPosition", "vaColor", "vaUV0", "vaUV1", "vaUV2", "vaNormal");

    /**
     * The per-vertex identities Chimera's lanes serve, as Iris's EntityPatcher rewrites them. Iris binds no
     * {@code Tangent}, so it reads GL's default.
     */
    private static final Set<String> CHIMERA_SERVED = Set.of(
            "entityId", "blockEntityId", "currentRenderedItemId");

    private static final Map<String, String> DEFAULTS = Map.ofEntries(
            Map.entry("float", "0.0"), Map.entry("vec2", "vec2(0.0)"), Map.entry("vec3", "vec3(0.0)"),
            Map.entry("vec4", "vec4(0.0, 0.0, 0.0, 1.0)"),
            Map.entry("int", "0"), Map.entry("ivec2", "ivec2(0)"), Map.entry("ivec3", "ivec3(0)"),
            Map.entry("ivec4", "ivec4(0, 0, 0, 1)"),
            Map.entry("uint", "0u"), Map.entry("uvec2", "uvec2(0u)"), Map.entry("uvec3", "uvec3(0u)"),
            Map.entry("uvec4", "uvec4(0u, 0u, 0u, 1u)"));

    /** The unit tangent to +Z, Iris's normal for a draw without one. */
    static final String TANGENT = "vec4(0.0, -1.0, 0.0, 1.0)";

    private static final Set<List<String>> INPUT_QUALIFIERS = Set.of(List.of("attribute"), List.of("in"));

    /** Whether Iris leaves {@code name} without vertex data in every vertex format. */
    static boolean irisUnbound(String name) {
        return !IRIS_BOUND.contains(name) && !CHIMERA_SERVED.contains(name);
    }

    /** GL's default generic attribute value cut to {@code type}; null for a type an attribute cannot have. */
    static String defaultValue(String type) {
        return DEFAULTS.get(type);
    }

    /** What an input {@code name} reads, cut to {@code type}; {@code tangent}, a vec4, is what at_tangent reads. */
    static String value(String name, String type, String tangent) {
        if (!name.equals("at_tangent")) return defaultValue(type);
        return switch (type) {
            case "vec4" -> tangent;
            case "vec3" -> tangent + ".xyz";
            case "vec2" -> tangent + ".xy";
            case "float" -> tangent + ".x";
            default -> defaultValue(type);
        };
    }

    /**
     * Each plain {@code attribute} or {@code in} declaration whose name {@code unbound} accepts
     * becomes {@code const type name = default;}. An input with a layout keeps its declaration:
     * its explicit location decides what it reads.
     */
    static String substitute(String source, Predicate<String> unbound) {
        if (source == null || source.isEmpty()) return source;
        GlslTree tree = GlslTree.parse(source);
        List<GlslDeclarations.TextEdit> edits = new ArrayList<>();
        for (GlslDeclarations.Variable variable : GlslDeclarations.variables(tree)) {
            String value = value(variable.name(), variable.type(), TANGENT);
            if (value == null || !variable.plain() || !INPUT_QUALIFIERS.contains(variable.qualifiers())
                    || !unbound.test(variable.name())) {
                continue;
            }
            edits.add(new GlslDeclarations.TextEdit(tree.offset(variable.declaration().range().start()),
                    tree.offset(variable.declaration().range().end()),
                    "const " + variable.type() + " " + variable.name() + " = " + value + ";"));
        }
        return GlslDeclarations.apply(source, edits);
    }
}
