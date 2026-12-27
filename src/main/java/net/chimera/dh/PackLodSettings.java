// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.dh;

import com.seibel.distanthorizons.api.enums.config.EDhApiGrassSideRendering;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTransparency;
import com.seibel.distanthorizons.core.config.Config;
import com.seibel.distanthorizons.core.config.types.ConfigEntry;
import java.util.ArrayList;
import java.util.List;
import net.chimera.ChimeraMod;

/**
 * Has Distant Horizons build its terrain for a shader pack as it does beside Iris. The vertex format of Iris's packs
 * has no texture coordinates, so there Distant Horizons leaves out what would show without a texture as a solid card.
 * Its API lacks most of these settings; they are held as the API holds one, which leaves the player's choice alone.
 */
final class PackLodSettings {
    /** Shown in Distant Horizons' settings beside those that Chimera holds. */
    private static final String NAME = "Chimera";
    /** How far out LODs start beside Iris, of the game's own distance, where the player leaves it to the mod. */
    private static final float START = 0.2F;

    private final List<ConfigEntry<?>> held = new ArrayList<>();
    private boolean failed;

    /**
     * For each client tick while a pack draws LODs, as the player can still change what isn't held. After the first,
     * and after {@link #release}, the caller has everything built again (clearRenderDataCache).
     */
    void hold() {
        if (failed) return;
        guarded(() -> {
            hold(Config.Client.Advanced.Graphics.Model.enableBlockModels, false);
            // what it falls back to by itself in Iris's format (LodQuadBuilder)
            ConfigEntry<EDhApiGrassSideRendering> grass = Config.Client.Advanced.Graphics.Quality.grassSideRendering;
            if (grass.get() == EDhApiGrassSideRendering.GRASS_TOP_BLOCK) {
                hold(grass, EDhApiGrassSideRendering.FADE_TO_DIRT);
            }
            // held for as long as Iris is installed (AbstractModInitializer)
            hold(Config.Client.Advanced.Graphics.Quality.transparency, EDhApiTransparency.COMPLETE);
            // negative is automatic (RenderUtil)
            ConfigEntry<Float> start = Config.Client.Advanced.Graphics.Culling.overdrawPrevention;
            if (start.get() < 0) hold(start, START);
        });
    }

    /** Gives the player's own back. */
    void release() {
        guarded(() -> {
            held.forEach(setting -> setting.setApiValueWithoutFiringEvents(null, null));
            held.clear();
        });
    }

    /** Without the events, which would have everything built a second time a moment later. */
    private <T> void hold(ConfigEntry<T> setting, T value) {
        if (value.equals(setting.get())) return;
        setting.setApiValueWithoutFiringEvents(value, NAME);
        if (!held.contains(setting)) held.add(setting);
    }

    /** These aren't part of Distant Horizons' API, so another version may lack one. */
    private void guarded(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException | LinkageError failure) {
            if (failed) return;
            failed = true;
            ChimeraMod.LOGGER.warn("[chimera] Distant Horizons' terrain may look wrong with shader packs: {}",
                    failure.toString());
        }
    }
}
