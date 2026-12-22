// SPDX-License-Identifier: LGPL-3.0-only

package net.chimera.gui;

import net.chimera.config.ChimeraConfig;
import net.chimera.config.CreateShadows;
import net.chimera.render.ChimeraRenderer;
import net.chimera.render.PackCreateShadows;
import net.chimera.render.shader.InstancedPasses.Casters;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.vulkanmod.config.option.CyclingOption;
import net.vulkanmod.config.option.Option;
import net.vulkanmod.config.option.PerformanceImpact;
import net.vulkanmod.config.option.RangeOption;

/**
 * Which of Create's parts cast shadows, and how far away. Both leave it to the pack until changed, and their tooltips
 * say what the loaded pack does as it is set now. Both take effect on the next frame.
 */
final class CreateShadowOptions {
    /** In blocks. */
    private static final int DISTANCE_STEP = 16;
    private static final String SHADOWS = "options.chimera.createShadows";
    private static final String DISTANCE = "options.chimera.createShadowDistance";

    private CreateShadowOptions() {}

    static CyclingOption<CreateShadows> shadows(ChimeraConfig config, Option<Boolean> instancing) {
        CyclingOption<CreateShadows> shadows = new LockableCyclingOption<>(Component.translatable(SHADOWS),
                CreateShadows.values(), config::setCreateShadows, config::createShadows);
        shadows.setTranslator(choice -> Component.translatable(SHADOWS + "." + PerformancePage.key(choice)));
        shadows.setTooltip(choice -> tooltip(SHADOWS, instancing.getNewValue()
                ? shadowsState(choice, packLoaded(), ChimeraRenderer.packCreateShadows())
                : Component.translatable(SHADOWS + ".instancing")));
        shadows.setImpact(PerformanceImpact.HIGH);
        shadows.setActivationFn(instancing::getNewValue);
        return shadows;
    }

    /**
     * The slider's left end follows the pack, and its right end is where the pack's shadows end; a farther saved
     * distance stays saved for packs that reach it. Only culled parts know how far away they are.
     */
    static RangeOption distance(ChimeraConfig config, Option<Boolean> instancing, Option<Boolean> culling,
                                Option<CreateShadows> shadows) {
        int most = most(ChimeraRenderer.packCreateShadows());
        RangeOption distance = new LockableRangeOption(Component.translatable(DISTANCE), 0, most, DISTANCE_STEP,
                blocks -> distanceText(blocks, ChimeraRenderer.packCreateShadows()),
                config::setCreateShadowDistance, () -> Math.min(config.createShadowDistance(), most));
        distance.setTooltip(blocks -> {
            if (!instancing.getNewValue()) return tooltip(DISTANCE, Component.translatable(SHADOWS + ".instancing"));
            if (shadows.getNewValue() == CreateShadows.OFF) {
                return tooltip(DISTANCE, Component.translatable(DISTANCE + ".off"));
            }
            if (!culling.getNewValue()) return tooltip(DISTANCE, Component.translatable(DISTANCE + ".culling"));
            return tooltip(DISTANCE, distanceState(blocks, packLoaded(), ChimeraRenderer.packCreateShadows()));
        });
        distance.setImpact(PerformanceImpact.MEDIUM);
        distance.setActivationFn(() -> instancing.getNewValue() && culling.getNewValue()
                && shadows.getNewValue() != CreateShadows.OFF);
        return distance;
    }

    /** The slider's right end: the first step at or past where {@code pack}'s shadows end. */
    static int most(PackCreateShadows pack) {
        if (pack == null) return ChimeraConfig.MAX_CREATE_SHADOW_DISTANCE;
        int steps = Math.ceilDiv(pack.reach(), DISTANCE_STEP);
        return Math.clamp((long) steps * DISTANCE_STEP, DISTANCE_STEP, ChimeraConfig.MAX_CREATE_SHADOW_DISTANCE);
    }

    static Component distanceText(int blocks, PackCreateShadows pack) {
        if (blocks == 0) return Component.translatable(SHADOWS + ".pack");
        return Component.translatable(DISTANCE + ".blocks", pack == null ? blocks : Math.min(blocks, pack.reach()));
    }

    /** Which parts cast, and whether that is the pack's doing; {@code pack} is null when it draws no shadows. */
    static Component shadowsState(CreateShadows choice, boolean packLoaded, PackCreateShadows pack) {
        if (pack == null) return noShadows(packLoaded);
        Casters casters = choice == CreateShadows.PACK ? pack.casters() : Casters.of(choice, null);
        String who = casters.entities() ? casters.blockEntities() ? "all" : "contraptions"
                : casters.blockEntities() ? "static" : "none";
        return decided(choice == CreateShadows.PACK, Component.translatable(SHADOWS + ".casts." + who));
    }

    /** How far away parts cast, and whether that is the pack's doing. */
    static Component distanceState(int blocks, boolean packLoaded, PackCreateShadows pack) {
        if (pack == null) return noShadows(packLoaded);
        if (blocks == 0) return decided(true, Component.translatable(DISTANCE + ".upTo", pack.distance()));
        return decided(false, blocks >= pack.reach() ? Component.translatable(DISTANCE + ".reach", pack.reach())
                : Component.translatable(DISTANCE + ".upTo", blocks));
    }

    private static Component noShadows(boolean packLoaded) {
        return Component.translatable(SHADOWS + (packLoaded ? ".noShadows" : ".noPack"));
    }

    private static Component decided(boolean byPack, Component what) {
        return Component.translatable(SHADOWS + (byPack ? ".following" : ".overriding"), what);
    }

    private static boolean packLoaded() {
        return ChimeraRenderer.loadedPack() != null;
    }

    private static MutableComponent tooltip(String option, Component state) {
        return Component.translatable(option + ".tooltip").append("\n\n")
                .append(state.copy().withStyle(ChatFormatting.GOLD));
    }
}
