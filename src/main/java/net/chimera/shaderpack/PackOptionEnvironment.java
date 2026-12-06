// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.chimera.shaderpack.options.OptionValues;
import net.chimera.shaderpack.options.ShaderPackOptions;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What a pack's options bring to reading its shaders.properties, as Iris preprocesses that file: an on toggle is
 * {@code 1} and a choice its value. {@code toggles} lets a program switch read an off toggle as false. Undeclared
 * names are not macros, whatever the sources define. {@code zeroedUniforms} are custom uniforms DLSS reads as zero.
 */
record PackOptionEnvironment(Map<String, String> macros, Set<String> toggles, Set<String> disabledPrograms,
                             Set<String> zeroedUniforms) {
    PackOptionEnvironment {
        macros = Map.copyOf(macros);
        toggles = Set.copyOf(toggles);
        disabledPrograms = Set.copyOf(disabledPrograms);
        zeroedUniforms = Set.copyOf(zeroedUniforms);
    }

    static PackOptionEnvironment of(ShaderPackOptions pack, OptionValues values, Set<String> disabledPrograms,
                                    Set<String> zeroedUniforms) {
        Map<String, String> macros = new TreeMap<>();
        pack.options().toggles().keySet().forEach(name -> {
            if (values.toggleOrDefault(name)) macros.put(name, "1");
        });
        pack.options().choices().keySet().forEach(name -> macros.put(name, values.choiceOrDefault(name)));
        return new PackOptionEnvironment(macros, pack.options().toggles().keySet(), disabledPrograms,
                zeroedUniforms);
    }

    /** The pack's options at their defaults, for a pack read without a staged load. */
    static PackOptionEnvironment defaults(Path shadersDir) {
        if (shadersDir == null || !Files.isDirectory(shadersDir)) {
            return new PackOptionEnvironment(Map.of(), Set.of(), Set.of(), Set.of());
        }
        ShaderPackOptions pack = ShaderPackOptions.load(shadersDir, Map.of());
        return of(pack, pack.values(), Set.copyOf(pack.profileDisabledPrograms(pack.values())), Set.of());
    }
}
