// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.electronwill.nightconfig.toml.TomlParser;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import net.chimera.ChimeraMod;
import net.chimera.LoadedMods;
import net.chimera.render.PackLodInputs;
import net.neoforged.fml.loading.FMLPaths;
import org.apache.maven.artifact.versioning.ArtifactVersion;

/** Whether a Distant Horizons whose terrain Chimera can draw is installed; safe to load without it. */
public final class DhMod {
    /** The first with the compact quads {@code lod_vertex.glsl} reads. */
    public static final String OLDEST = "3.5.0";

    /** Why the installed version shows no distant terrain; the settings page has a line for each. */
    public enum Refusal {
        /** Older than {@link #OLDEST}. */
        OUTDATED,
        /** Its API is another than the one Chimera draws through. */
        API,
        /** It lacks a class that Chimera's use. */
        INCOMPLETE,
        /** The graphics driver lacks what Chimera draws it with. */
        DRIVER
    }

    private static volatile boolean running;
    private static volatile Refusal refusal;

    private DhMod() {
    }

    public static boolean supported() {
        ArtifactVersion version = LoadedMods.version("distanthorizons");
        return version != null && LoadedMods.within(version, "[" + OLDEST + ",)");
    }

    /** Whether its terrain will draw if nothing goes wrong, for a pack that loads before any mod is constructed. */
    public static boolean expected() {
        return supported() && switchedOn(FMLPaths.CONFIGDIR.get().resolve("DistantHorizons.toml"));
    }

    /** Whether the player has it draw, as its own config file says; without one it does. */
    static boolean switchedOn(Path config) {
        try (Reader file = Files.newBufferedReader(config)) {
            Object mode = new TomlParser().parse(file).get("client.advanced.debugging.rendererMode");
            return mode == null || mode.toString().equalsIgnoreCase("DEFAULT");
        } catch (IOException | RuntimeException unreadable) {
            return true;
        }
    }

    /** Null while its terrain draws, and without it. */
    public static Refusal refusal() {
        return refusal;
    }

    static void refuse(Refusal reason) {
        refusal = reason;
    }

    /** Has Chimera draw the terrain of a supported version, or says why it doesn't. */
    public static void start() {
        ArtifactVersion version = LoadedMods.version("distanthorizons");
        if (supported()) {
            // a method reference would load the class out here
            start(() -> DistantHorizons.register());
        } else if (version != null) {
            refuse(Refusal.OUTDATED);
            ChimeraMod.LOGGER.warn("[chimera] Distant Horizons {} loaded; its terrain needs {} or newer", version,
                    OLDEST);
        }
    }

    /** A later version may lack a class that Chimera's use, which must not stop the game from starting. */
    static void start(Runnable register) {
        try {
            register.run();
            running = true;
        } catch (RuntimeException | LinkageError failure) {
            refuse(Refusal.INCOMPLETE);
            // a pack that loaded for it loads again in the first world (PackReload)
            PackLodInputs.leave();
            ChimeraMod.LOGGER.error("[chimera] Distant Horizons {} is not one Chimera can draw the terrain of: {}",
                    LoadedMods.version("distanthorizons"), failure.toString());
        }
    }

    /** Whether {@link DistantHorizons} works; without that, not even its class may load. */
    public static boolean running() {
        return running;
    }
}
