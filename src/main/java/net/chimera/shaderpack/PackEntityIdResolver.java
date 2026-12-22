// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.shaderpack;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityType;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/** The pack's entity.properties ids, as the entity adapter and the entityId uniform read them. */
public final class PackEntityIdResolver {
    private static final Pattern NAME = Pattern.compile("[a-z0-9_.-]+(?::[a-z0-9_./-]+)?");

    private final Map<String, Integer> ids;
    private final List<String> deviations;
    private final boolean present;

    private PackEntityIdResolver(Map<String, Integer> ids, List<String> deviations, boolean present) {
        this.ids = Collections.unmodifiableMap(new TreeMap<>(ids));
        this.deviations = deviations.stream().distinct().sorted().toList();
        this.present = present;
    }

    public record ParseResult(
            PackEntityIdResolver resolver,
            boolean present,
            String sourceHash,
            List<String> deviations
    ) {
        public ParseResult {
            resolver = resolver == null ? empty() : resolver;
            deviations = deviations == null ? List.of() : deviations.stream().distinct().sorted().toList();
        }
    }

    /**
     * Reads entity.properties as Iris's IdMap.parseEntityIdMap does, with the id-map {@code macros}; a later key
     * wins for the same entity. An id outside the vertex attribute's 0 to 65535 is reported and dropped.
     */
    public static ParseResult parse(Path shadersDir, Map<String, String> macros) {
        IdMapProperties.Loaded file = IdMapProperties.read(shadersDir, "entity.properties", macros);
        if (!file.present()) {
            return new ParseResult(empty(), false, null, List.of());
        }
        Set<String> deviations = new TreeSet<>();
        if (file.failure() != null) {
            deviations.add("ENTITY_PROPERTIES_" + file.failure());
        }
        List<String> invalidKeys = new ArrayList<>();
        Map<String, Integer> ids = new TreeMap<>();
        IdMapProperties.ids(file.entries(), "entity.", invalidKeys).forEach((name, id) -> {
            if (id < 0 || id > 0xFFFF) {
                deviations.add("ENTITY_ID_UNSUPPORTED:" + id);
            } else {
                ids.put(name, id);
            }
        });
        invalidKeys.forEach(key -> deviations.add("ENTITY_ID_UNSUPPORTED:" + key));
        boolean usable = !ids.isEmpty();
        if (usable) {
            deviations.add("ENTITY_ID_MAP_APPLIED");
        }
        return new ParseResult(new PackEntityIdResolver(ids, List.copyOf(deviations), usable),
                usable, file.sourceHash(), List.copyOf(deviations));
    }

    public static PackEntityIdResolver empty() {
        return new PackEntityIdResolver(Map.of(), List.of(), false);
    }

    /** Vertex attribute id for a registry name: 0 without a map, Iris's unsigned sentinel for an unknown name. */
    public int resolveName(String name) {
        String normalized = normalizeName(name);
        if (!present) {
            return 0;
        }
        return normalized == null ? 0xFFFF : ids.getOrDefault(normalized, 0xFFFF);
    }

    /** Whether the pack gives {@code name}, a namespaced one, an id. */
    public boolean lists(String name) {
        return name != null && ids.containsKey(name);
    }

    /** The id Iris's entityId uniform reads, where an unknown name in a present map reads -1. */
    public int uniformId(String name) {
        int id = resolveName(name);
        return id == 0xFFFF ? -1 : id;
    }

    public int resolve(EntityType<?> type) {
        if (type == null) {
            return resolveName(null);
        }
        try {
            return resolveName(BuiltInRegistries.ENTITY_TYPE.getKey(type).toString());
        } catch (RuntimeException ignored) {
            return resolveName(null);
        }
    }

    public boolean present() {
        return present;
    }

    public Map<String, Integer> mappings() {
        return ids;
    }

    public List<String> deviations() {
        return deviations;
    }

    private static String normalizeName(String value) {
        if (value == null || value.isBlank() || !NAME.matcher(value).matches()) {
            return null;
        }
        return value.indexOf(':') < 0 ? "minecraft:" + value : value;
    }
}
