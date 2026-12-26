// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * A bound terrain program's fragment stage for its depth alone: without outputs, so the compiler keeps only what
 * decides whether a pixel is thrown away.
 */
final class TerrainDepthStage {
    interface Compiler {
        /** {@code stage} is {@link PackDevice#STAGE_VERTEX} or {@link PackDevice#STAGE_FRAGMENT}. */
        byte[] compile(String source, int stage);
    }

    /** Why drawing the depth apart from the colours would not give what one draw does. */
    static final class Refusal extends IllegalArgumentException {
        Refusal(String reason) {
            super(reason);
        }
    }

    private TerrainDepthStage() {}

    /**
     * @param blends the program's blend for each attachment, null where it leaves that to the layer, which has none
     * @throws Refusal when the program can only be drawn whole
     */
    static String of(String vertex, String fragment, BetweenStages between, PackBlendPlan.Mode[] blends,
                     Compiler compiler) {
        if (!between.present().isEmpty()) throw new Refusal("it has a geometry or tessellation stage");
        if (blends != null) {
            for (PackBlendPlan.Mode blend : blends) {
                if (blend != null && !blend.overwrites()) throw new Refusal("it blends");
            }
        }
        if (PackPipelines.writesDepth(fragment)) throw new Refusal("it writes its own depth");
        String depth = withoutOutputs(fragment);
        refuse("vertex", SpirvSideEffects.of(compiler.compile(vertex, PackDevice.STAGE_VERTEX)));
        refuse("fragment", SpirvSideEffects.of(compiler.compile(fragment, PackDevice.STAGE_FRAGMENT)));
        return depth;
    }

    /** A hash of what the driver is given for the program drawn {@code whole} and for its {@code depth} alone. */
    static String identity(String vertex, String whole, String depth, int[] formats, Compiler compiler) {
        return ConformanceReport.sha256(String.join(" ",
                ConformanceReport.sha256(compiler.compile(vertex, PackDevice.STAGE_VERTEX)),
                ConformanceReport.sha256(compiler.compile(whole, PackDevice.STAGE_FRAGMENT)),
                ConformanceReport.sha256(compiler.compile(depth, PackDevice.STAGE_FRAGMENT)),
                Arrays.toString(formats)).getBytes(StandardCharsets.UTF_8));
    }

    private static void refuse(String stage, String effect) {
        if (effect != null) throw new Refusal("its " + stage + " stage " + effect);
    }

    private static String withoutOutputs(String fragment) {
        GlslTree tree;
        try {
            tree = GlslTree.parse(fragment);
        } catch (GlslParser.ParseFailure failure) {
            throw new Refusal("its fragment stage doesn't parse: " + failure.getMessage());
        }
        List<GlslTree.Edit> edits = new ArrayList<>();
        for (GlslTree.External external : tree.externals()) {
            // such as early_fragment_tests, which writes depth for a pixel then thrown away
            if (GlslDeclarations.qualifiersOnly(external)
                    && qualified(tree, ((GlslTree.Declaration) external).qualifiers(), "in")) {
                throw new Refusal("its fragment stage declares " + tree.text(external.range()));
            }
            if (!(external instanceof GlslTree.Declaration declaration) || declaration.type() == null
                    || !qualified(tree, declaration.qualifiers(), "out")) {
                continue;
            }
            for (GlslTree.Declarator declarator : declaration.declarators()) {
                // such as gl_FragDepth with a promise of how it will differ
                String name = tree.text(declarator.name());
                if (name.startsWith("gl_")) throw new Refusal("its fragment stage declares " + name);
            }
            edits.add(new GlslTree.Edit(new GlslTree.Range(declaration.range().start(),
                    declaration.type().range().start()), ""));
        }
        for (GlslLexer.Token token : tree.tokens()) {
            if (token.identifier("gl_SampleMask")) throw new Refusal("its fragment stage writes a sample mask");
        }
        return tree.print(edits);
    }

    private static boolean qualified(GlslTree tree, List<GlslTree.Qualifier> qualifiers, String keyword) {
        return qualifiers.stream().anyMatch(value -> tree.text(value.keyword()).equals(keyword));
    }
}
