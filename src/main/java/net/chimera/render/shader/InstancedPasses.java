// SPDX-License-Identifier: LGPL-3.0-only
package net.chimera.render.shader;

import net.chimera.config.ChimeraConfig;
import net.chimera.config.CreateShadows;
import net.chimera.render.ShadowCullingFrustum;
import net.chimera.shaderpack.PackDevice;
import net.chimera.shaderpack.ShadowCasterDirectives;

/** A pack can ask for the level's instances before Flywheel's opaque draw, then draw the see-through parts later. */
public final class InstancedPasses {
    /**
     * Which instances cast: contraptions and packages as entities, Create's other parts as block entities, and the
     * game's own of both, whose shadows the player's choice for Create leaves alone.
     */
    public record Casters(boolean entities, boolean blockEntities, boolean gameEntities, boolean gameBlockEntities) {
        /**
         * What {@code pack} says of ordinary entities and block entities. Its shadowLightBlockEntities alone casts
         * none: an instance does not say whether its block gives light.
         */
        public static Casters of(ShadowCasterDirectives pack) {
            return new Casters(pack.entities(), pack.blockEntities(), pack.entities(), pack.blockEntities());
        }

        /** These, unless the player's {@code choice} is another. */
        public Casters under(CreateShadows choice) {
            return switch (choice) {
                case PACK -> this;
                case OFF -> new Casters(false, false, gameEntities, gameBlockEntities);
                case CONTRAPTIONS -> new Casters(true, false, gameEntities, gameBlockEntities);
                case ALL -> new Casters(true, true, gameEntities, gameBlockEntities);
            };
        }

        public boolean any() {
            return entities || blockEntities || gameEntities || gameBlockEntities;
        }
    }

    /** Draws what the opaque passes left for later. */
    public interface Drawer {
        /** After the deferred passes, what separateEntityDraws holds back for them. */
        void drawHeld();

        /** After translucent terrain. */
        void drawTranslucent();

        /** The see-through rest, after the pre-translucent shadow copy, so packs tint the light through them. */
        void drawSeeThroughShadowCasters();
    }

    private static Runnable dispatch;
    private static Casters casters;
    private static Drawer drawer;
    private static ShadowCullingFrustum cullVolume;

    private InstancedPasses() {}

    /** Drops an unused dispatch or a skipped translucent pass with its world window. */
    static void reset() {
        dispatch = null;
        drawer = null;
    }

    /** Flywheel has started this frame's plan. Its dispatcher waits for the plan before drawing. */
    public static void offerShadowDraw(Runnable draw) {
        dispatch = draw;
    }

    /** Who casts while the light's matrices are set; null for Flywheel's ordinary draw. */
    public static Casters casters() {
        return casters;
    }

    /**
     * Before the shadow pass draws, with no render pass open: Flywheel prepares the frame, culling its instances
     * against the camera and {@code volume}, and draws nothing yet.
     */
    public static void cullInstances(ShadowCullingFrustum volume) {
        Runnable draw = dispatch;
        if (draw == null || !culls()) return;
        cullVolume = volume;
        try {
            draw.run();
        } finally {
            cullVolume = null;
        }
    }

    /** Whether instances are culled: switched on, on a device whose indirect draws take a first instance. */
    public static boolean culls() {
        return ChimeraConfig.get().flywheelCulling()
                && PackDevice.current().features().contains("drawIndirectFirstInstance");
    }

    /** The shadow volume while the instances are culled ahead of the shadow pass; null otherwise. */
    public static ShadowCullingFrustum cullVolume() {
        return cullVolume;
    }

    public static void set(Drawer next) {
        drawer = next;
    }

    /** Forgets {@code gone} if it is the one set. */
    public static void clear(Drawer gone) {
        if (drawer == gone) drawer = null;
    }

    public static void drawHeld() {
        if (drawer != null) drawer.drawHeld();
    }

    public static void drawTranslucent() {
        if (drawer != null) drawer.drawTranslucent();
    }

    public static void drawShadowCasters(Casters wanted) {
        Runnable draw = dispatch;
        dispatch = null;
        if (draw == null || !wanted.any()) return;
        casters = wanted;
        try {
            draw.run();
        } finally {
            casters = null;
        }
    }

    public static void drawSeeThroughShadowCasters() {
        if (drawer != null) drawer.drawSeeThroughShadowCasters();
    }
}
