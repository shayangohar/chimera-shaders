// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * One pack program's stage sources, as loaded and, once preprocessed, as prepared. One that ships a fragment stage
 * alone has {@link #DEFAULT_VERTEX}, without a path.
 */
public record PackProgram(
        String name,
        String fragmentSource,
        Path fragmentPath,
        String vertexSource,
        Path vertexPath,
        Path sourceRoot,
        String preparedFragmentSource,
        String preparedVertexSource,
        List<String> preparationDeviations,
        String variantFolder,
        Map<String, PreparedShaderSource> preparedSources
) {
    /**
     * The vertex stage Iris writes for a lone fragment stage (ProgramSet.readProgramSource). Its varyings are what
     * LegacyShaderNormalizer makes of the fragment's gl_TexCoord and gl_Color; one the pack named itself reads zero.
     */
    static final String DEFAULT_VERTEX = """
            #version 120
            varying vec4 chimera_TexCoord0;
            varying vec4 chimera_TexCoord1;
            varying vec4 chimera_TexCoord2;
            varying vec4 irs_Color;
            void main() {
                gl_Position = ftransform();
                chimera_TexCoord0 = gl_TextureMatrix[0] * gl_MultiTexCoord0;
                chimera_TexCoord1 = gl_TextureMatrix[1] * gl_MultiTexCoord1;
                chimera_TexCoord2 = gl_TextureMatrix[1] * gl_MultiTexCoord2;
                irs_Color = gl_Color;
            }
            """;

    public PackProgram(String name, String fragmentSource, Path fragmentPath,
                       String vertexSource, Path vertexPath) {
        this(name, fragmentSource, fragmentPath, vertexSource, vertexPath,
                null, null, null, List.of(), "", Map.of());
    }

    public PackProgram(String name, String fragmentSource, Path fragmentPath) {
        this(name, fragmentSource, fragmentPath, null, null);
    }

    public PackProgram {
        if (vertexSource == null && fragmentSource != null) {
            vertexSource = DEFAULT_VERTEX;
            vertexPath = null;
        }
        preparationDeviations = preparationDeviations == null
                ? List.of()
                : preparationDeviations.stream().distinct().sorted().toList();
        variantFolder = variantFolder == null ? "" : variantFolder;
        preparedSources = preparedSources == null
                ? Map.of()
                : Collections.unmodifiableMap(new TreeMap<>(preparedSources));
    }

    public String executableFragmentSource() {
        return preparedFragmentSource != null ? preparedFragmentSource : fragmentSource;
    }

    public String executableVertexSource() {
        return preparedVertexSource != null ? preparedVertexSource : vertexSource;
    }

    /**
     * The geometry and tessellation stages beside the fragment file that Iris runs between the vertex and fragment
     * stages. A program that resolves to this one runs them too.
     */
    public List<String> geometryStages(boolean tessellation) {
        return geometryStageFiles().keySet().stream()
                .filter(stage -> runsBetweenStages(stage, tessellation))
                .toList();
    }

    /** Every geometry and tessellation stage file beside the fragment stage, by stage name, run or not. */
    public Map<String, Path> geometryStageFiles() {
        if (fragmentPath == null || fragmentPath.getFileName() == null) return Map.of();
        String file = fragmentPath.getFileName().toString();
        int dot = file.lastIndexOf('.');
        String base = dot < 0 ? file : file.substring(0, dot);
        Map<String, Path> files = new TreeMap<>();
        GEOMETRY_STAGE_FILES.forEach((extension, stage) -> {
            Path path = fragmentPath.resolveSibling(base + extension);
            if (Files.isRegularFile(path)) files.put(stage, path);
        });
        return files;
    }

    /**
     * Prepared sources of the stages Iris runs between the vertex and fragment stages, by stage name: geometry,
     * and the tessellation stages when {@code tessellation}.
     */
    public Map<String, String> preparedGeometryStages(boolean tessellation) {
        Map<String, String> sources = new TreeMap<>();
        preparedSources.forEach((stage, prepared) -> {
            if (runsBetweenStages(stage, tessellation) && prepared.source() != null) {
                sources.put(stage, prepared.source());
            }
        });
        return sources;
    }

    /**
     * Whether Iris's ProgramSet.readProgramSource runs a stage of this name between the vertex and fragment
     * stages: geometry whenever its file exists, tessellation only when the pack enables TESSELLATION_SHADERS.
     */
    public static boolean runsBetweenStages(String stage, boolean tessellation) {
        return stage.equals("geometry") || tessellation && (stage.equals("tess_control")
                || stage.equals("tess_evaluation"));
    }

    private static final Map<String, String> GEOMETRY_STAGE_FILES = new TreeMap<>(Map.of(
            ".gsh", "geometry", ".tcs", "tess_control", ".tes", "tess_evaluation"));
}
