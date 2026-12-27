// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.fsr;

import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The structs of AMD's C headers, laid out as C lays them out on 64-bit Windows. */
final class CHeader {
    private static final Pattern STRUCT = Pattern.compile("struct\\s+(\\w+)\\s*\\{((?:[^{}]|\\{[^{}]*})*)}");
    private static final Pattern UNION = Pattern.compile("union\\s*\\{([^;]*;)[^}]*}\\s*;");
    private static final Pattern ALIAS = Pattern.compile("typedef\\s+(\\w+)\\s+(\\w+)\\s*;");
    private static final Pattern MEMBER = Pattern.compile("(.*?)(\\w+)(\\[\\d+])?$", Pattern.DOTALL);
    private static final Pattern ARRAY = Pattern.compile("(.*)\\[(\\d+)]");
    /** Structs of other headers, all of which align as a pointer does. */
    private static final Map<String, Integer> FOREIGN = Map.of("VkSwapchainCreateInfoKHR",
            VkSwapchainCreateInfoKHR.SIZEOF);
    private static final Map<String, Integer> SCALARS = Map.of("uint32_t", 4, "int32_t", 4, "float", 4, "bool", 1,
            "uint64_t", 8);

    private final Map<String, String> bodies = new HashMap<>();
    private final Map<String, String> aliases = new HashMap<>();

    CHeader(Path... files) throws IOException {
        for (Path file : files) {
            String text = Files.readString(file).replaceAll("//[^\n]*", "");
            Matcher struct = STRUCT.matcher(text);
            // a union's members share a place, so its first stands for it
            while (struct.find()) bodies.put(struct.group(1), UNION.matcher(struct.group(2)).replaceAll("$1"));
            Matcher alias = ALIAS.matcher(text);
            while (alias.find()) aliases.put(alias.group(2), alias.group(1));
        }
    }

    int size(String struct) {
        int end = 0;
        int widest = 1;
        for (Map.Entry<String, String> member : members(struct).entrySet()) {
            widest = Math.max(widest, alignment(member.getValue()));
            end = align(end, alignment(member.getValue())) + typeSize(member.getValue());
        }
        return align(end, widest);
    }

    /** The offset of {@code path}, such as color.description.width, in {@code struct}. */
    int offset(String struct, String path) {
        String[] names = path.split("\\.", 2);
        int at = 0;
        for (Map.Entry<String, String> member : members(struct).entrySet()) {
            String type = member.getValue();
            at = align(at, alignment(type));
            if (member.getKey().equals(names[0])) return names.length == 1 ? at : at + offset(type, names[1]);
            at += typeSize(type);
        }
        throw new IllegalArgumentException(struct + " has no " + names[0]);
    }

    /** Each member's type by its name, in order; a pointer or a Vulkan handle or function reads as void*. */
    private Map<String, String> members(String struct) {
        String body = bodies.get(aliases.getOrDefault(struct, struct));
        if (body == null) throw new IllegalArgumentException("no struct " + struct);
        Map<String, String> members = new LinkedHashMap<>();
        for (String line : body.split(";")) {
            Matcher member = MEMBER.matcher(line.strip());
            if (!member.matches()) continue;
            String type = member.group(1).replaceAll("\\b(const|struct)\\b", "").strip();
            type = aliases.getOrDefault(type, type);
            boolean plain = SCALARS.containsKey(type) || FOREIGN.containsKey(type) || bodies.containsKey(type);
            String array = member.group(3) == null ? "" : member.group(3);
            members.put(member.group(2), (plain ? type : "void*") + array);
        }
        return members;
    }

    private int typeSize(String type) {
        Matcher array = ARRAY.matcher(type);
        if (array.matches()) return typeSize(array.group(1)) * Integer.parseInt(array.group(2));
        if (FOREIGN.containsKey(type)) return FOREIGN.get(type);
        return type.equals("void*") ? 8 : SCALARS.containsKey(type) ? SCALARS.get(type) : size(type);
    }

    private int alignment(String type) {
        Matcher array = ARRAY.matcher(type);
        if (array.matches()) return alignment(array.group(1));
        if (type.equals("void*") || FOREIGN.containsKey(type)) return 8;
        if (SCALARS.containsKey(type)) return SCALARS.get(type);
        return members(type).values().stream().mapToInt(this::alignment).max().orElse(1);
    }

    private static int align(int at, int bytes) {
        return (at + bytes - 1) / bytes * bytes;
    }
}
