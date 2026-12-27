// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.render.shader;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Reads Chimera's own shader assets (GLSL sources and pipeline JSON) from /assets/chimera/shaders/. */
public abstract class ChimeraShaderLoader {
    public static final String SHADERS_ROOT = "/assets/chimera/shaders/";

    private ChimeraShaderLoader() {}

    public static JsonObject loadJson(String relativePath) {
        try (InputStream stream = open(relativePath)) {
            String text = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            return JsonParser.parseString(text).getAsJsonObject();
        } catch (Exception e) {
            throw new RuntimeException("Failed to load chimera shader config: " + relativePath, e);
        }
    }

    public static String loadSource(String relativePath) {
        return loadAsset(SHADERS_ROOT + relativePath);
    }

    /** A shader kept outside the shaders folder, by its whole path. */
    public static String loadAsset(String path) {
        try (InputStream stream = openAsset(path)) {
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new RuntimeException("Failed to load chimera shader source: " + path, e);
        }
    }

    private static InputStream open(String relativePath) {
        return openAsset(SHADERS_ROOT + relativePath);
    }

    private static InputStream openAsset(String path) {
        InputStream stream = ChimeraShaderLoader.class.getResourceAsStream(path);
        if (stream == null) {
            throw new IllegalStateException("Missing chimera shader resource: " + path);
        }
        return stream;
    }
}
